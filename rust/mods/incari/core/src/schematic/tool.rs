//! The module's tool (SchematicsModule.Tool, Selection, AreaReader): while it's out the mouse picks
//! an area's two corners to save, or pushes and turns the schematic. Here are the area, and its
//! reading a part a tick; `session` runs them.
use super::data::{Builder, Schematic};
use super::spec::BlockSpec;
use super::{Blocks, UNKNOWN};
use std::collections::HashMap;

/// How far the tool picks a block, well past the player's reach: a big build's far corner.
pub const RANGE: f32 = 96.0;
/// The most blocks an area may hold: a cube about 160 blocks a side.
pub const MAX_BLOCKS: i64 = 1 << 22;
/// Blocks read a tick, at most.
pub const PER_TICK: i32 = 1 << 16;

/// What the mouse's buttons do.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub enum Tool {
    /// What the game has them do.
    #[default]
    None,
    /// Pick the two corners of an area to save.
    Select,
    /// Move and turn the schematic.
    Move,
}

/// The area picked: two opposite corners, in any order, both blocks in it.
#[derive(Clone, Copy, Debug, Default)]
pub struct Selection {
    pub corners: [Option<[i32; 3]>; 2],
}

impl Selection {
    /// Its lowest block and one past its highest, once both corners are picked.
    pub fn bounds(&self) -> Option<([i32; 3], [i32; 3])> {
        let (a, b) = (self.corners[0]?, self.corners[1]?);
        Some((
            std::array::from_fn(|i| a[i].min(b[i])),
            std::array::from_fn(|i| a[i].max(b[i]) + 1),
        ))
    }

    pub fn size(&self) -> Option<[i32; 3]> {
        self.bounds()
            .map(|(lo, hi)| std::array::from_fn(|i| hi[i] - lo[i]))
    }

    pub fn fits(&self) -> bool {
        self.size().is_some_and(|s| {
            s.iter()
                .try_fold(1i64, |v, &n| v.checked_mul(n.into()))
                .is_some_and(|v| v <= MAX_BLOCKS)
        })
    }

    /// "12 x 5 x 9".
    pub fn size_text(&self) -> String {
        self.size()
            .map_or_else(String::new, |[x, y, z]| format!("{x} x {y} x {z}"))
    }
}

/// Reads an area of the world into a schematic, so many blocks a tick: a big build read at once
/// would stop a Chromebook's game for a second or more. Where the client has no chunk the
/// schematic wants nothing, and `unloaded` counts it.
pub struct AreaReader {
    /// What the file will be called, without its extension.
    pub name: String,
    pub unloaded: u32,
    min: [i32; 3],
    size: [i32; 3],
    volume: i32,
    next: i32,
    builder: Builder,
    /// The palette index of each state seen so far.
    indices: HashMap<u32, usize>,
}

impl AreaReader {
    /// None while the area isn't picked, or is too big.
    pub fn new(name: String, area: &Selection, data_version: i32) -> Option<Self> {
        let ((min, _), size) = (area.bounds()?, area.size().filter(|_| area.fits())?);
        let mut builder = Builder::new(size[0], size[1], size[2]).ok()?;
        builder.describe(&name, "", "Litematic", data_version);
        Some(Self {
            name,
            unloaded: 0,
            min,
            size,
            volume: size.iter().product(),
            next: 0,
            builder,
            indices: HashMap::new(),
        })
    }

    /// Reads the next blocks; true once all are read.
    pub fn read(&mut self, blocks: &dyn Blocks) -> bool {
        let [sx, _, sz] = self.size;
        // Most blocks are their neighbour's: the map is asked only when the state changes.
        let mut last = (UNKNOWN, 0);
        for i in self.next..self.volume.min(self.next + PER_TICK) {
            let [x, y, z] = [i % sx, i / (sx * sz), i / sx % sz];
            let state = blocks.at(self.min[0] + x, self.min[1] + y, self.min[2] + z);
            if state == UNKNOWN {
                self.unloaded += 1;
                continue;
            }
            if state != last.0 {
                let builder = &mut self.builder;
                let index = *self
                    .indices
                    .entry(state)
                    .or_insert_with(|| builder.index(BlockSpec::parse(&blocks.text(state))));
                last = (state, index);
            }
            self.builder.set(x, y, z, last.1);
        }
        self.next = self.volume.min(self.next + PER_TICK);
        self.next == self.volume
    }

    /// How much is read, 0 to 100.
    pub fn percent(&self) -> i64 {
        100 * i64::from(self.next) / i64::from(self.volume)
    }

    /// What was read.
    pub fn build(self) -> Schematic {
        self.builder.build()
    }
}

/// What the player typed, as a file name every system takes: letters and digits of any language,
/// spaces and `-_.()`; anything else is a `_`. `fallback` if nothing's left.
pub fn file_name(typed: &str, fallback: &str) -> String {
    let mut name = String::new();
    for (i, c) in typed.trim().chars().take(64).enumerate() {
        let kept = c.is_alphanumeric() || " -_()".contains(c) || (c == '.' && i > 0);
        name.push(if kept { c } else { '_' });
    }
    // Windows drops a name's last dots and spaces.
    let name = name.trim_end_matches(['.', ' ']);
    if name.is_empty() { fallback } else { name }.to_owned()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn file_names_are_safe() {
        assert_eq!(file_name("../../etc: \"x\"", "f"), "_._.._etc_ _x_");
        assert_eq!(file_name(" .. ", "f"), "_");
        assert_eq!(file_name("  ", "f"), "f");
        assert_eq!(file_name("Schloß 2 (neu)", "f"), "Schloß 2 (neu)");
        assert_eq!(file_name(&"a".repeat(100), "f").len(), 64);
    }

    #[test]
    fn an_area_has_both_corners_in_it() {
        let mut s = Selection::default();
        s.corners[0] = Some([12, 70, -5]);
        assert_eq!(s.bounds(), None);
        s.corners[1] = Some([10, 71, -5]);
        assert_eq!(s.bounds(), Some(([10, 70, -5], [13, 72, -4])));
        assert_eq!(s.size_text(), "3 x 2 x 1");
        assert!(s.fits());
        s.corners[1] = Some([30_000_000, 320, 30_000_000]);
        assert!(!s.fits());
    }
}
