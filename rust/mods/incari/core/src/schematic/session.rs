//! The Schematics module's state (SchematicsModule.java), on the window's thread: one schematic at
//! a time, kept until another is chosen or it's unloaded, whatever world the player goes to. The
//! game side ticks it, hands it the chosen file, the module's keys and its action buttons, asks it
//! what to draw as ghosts and boxes, and shows its messages.
use super::data::Schematic;
use super::materials::Materials;
use super::nbt::Inflate;
use super::placement::Placement;
use super::tool::{self, AreaReader, Selection, Tool};
use super::verifier::{self, Verifier};
use super::{Blocks, Mirror, UNKNOWN, floor, formats};
use crate::framework::setting::Settings;
use crate::lang;
use std::cell::RefCell;
use std::rc::Rc;

pub const TITLE: &str = "Schematics";
/// At most this many boxes a frame, nearest sections first: thousands would slow a Chromebook.
pub const MAX_BOXES: usize = 1024;
/// Ticks between the material list's counts.
pub const MATERIAL_TICKS: u64 = 10;

/// What's shown as ghosts (choice `ghosts`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Ghosts {
    Missing,
    All,
    None,
}

/// Which of the schematic's layers are drawn (choice `layers`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Layers {
    All,
    Below,
    One,
}

/// The module's settings as drawing and checking read them.
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Look {
    pub ghosts: Ghosts,
    /// 10 to 90.
    pub opacity: i32,
    pub range: i32,
    pub layers: Layers,
    pub outline: bool,
    /// ARGB, opaque.
    pub outline_color: u32,
    pub highlight: bool,
    pub wrong_color: u32,
    pub state_color: u32,
    pub extra_color: u32,
    /// The tool's key, which the tool's panel names.
    pub tool_key: crate::input::Key,
}

impl Look {
    pub fn of(s: &Settings) -> Self {
        let opaque = |id: &str| 0xFF00_0000 | (s.color(id) & 0x00FF_FFFF);
        Self {
            ghosts: match s.choice("ghosts") {
                "all" => Ghosts::All,
                "none" => Ghosts::None,
                _ => Ghosts::Missing,
            },
            opacity: s.int("opacity").clamp(10, 90),
            range: s.int("range").clamp(16, 128),
            layers: match s.choice("layers") {
                "below" => Layers::Below,
                "one" => Layers::One,
                _ => Layers::All,
            },
            outline: s.bool("outline"),
            outline_color: opaque("outline-color"),
            highlight: s.bool("highlight"),
            wrong_color: opaque("wrong-color"),
            state_color: opaque("state-color"),
            extra_color: opaque("extra-color"),
            tool_key: s.key("tool-key"),
        }
    }

    /// The ghosts' alpha, 0 to 255.
    pub fn alpha(&self) -> u8 {
        (self.opacity as f32 * 255.0 / 100.0).round() as u8
    }
}

impl Default for Look {
    /// The module's defaults.
    fn default() -> Self {
        Self {
            ghosts: Ghosts::Missing,
            opacity: 45,
            range: 48,
            layers: Layers::All,
            outline: true,
            outline_color: 0xFF55_AAFF,
            highlight: true,
            wrong_color: 0xFFFF_3333,
            state_color: 0xFFFF_AA00,
            extra_color: 0xFFFF_55FF,
            tool_key: crate::input::Key::Keyboard(5),
        }
    }
}

/// Where the player is: their feet, Minecraft's yaw (0 faces south, 90 west) and pitch (90 straight
/// down), and their dimension (`dimension_key`).
#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Player {
    pub pos: [f64; 3],
    pub yaw: f32,
    pub pitch: f32,
    pub dimension: u64,
}

/// A dimension's id (`minecraft:the_nether`) as a number to keep in a `Copy` player: FNV-1a.
pub fn dimension_key(id: &str) -> u64 {
    id.bytes().fold(0xCBF2_9CE4_8422_2325, |h, b| {
        (h ^ u64::from(b)).wrapping_mul(0x0100_0000_01B3)
    })
}

/// Where a schematic in another dimension is, for the status panel: "In the Overworld".
pub fn where_placed(dimension: Option<u64>) -> Rc<str> {
    match dimension {
        Some(d) if d == dimension_key("minecraft:overworld") => lang::tr("In the Overworld"),
        Some(d) if d == dimension_key("minecraft:the_nether") => lang::tr("In the Nether"),
        Some(d) if d == dimension_key("minecraft:the_end") => lang::tr("In the End"),
        _ => lang::tr("In another dimension"),
    }
}

impl Player {
    pub fn block(&self) -> [i32; 3] {
        self.pos.map(floor)
    }
}

/// What a button or key asks of the schematic.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Action {
    /// Its corner to where the player stands.
    Here,
    /// Quarter turns clockwise (negative: anticlockwise).
    Turn(i32),
    /// East-west, then north-south, then not.
    Mirror,
    /// A block the way the player faces; back with `true`.
    Nudge(bool),
    /// Blocks up (negative: down).
    Raise(i32),
    /// The layer drawn, up or down.
    Layer(i32),
    Unload,
    /// The tool out to pick an area's corners.
    Select,
    /// The tool out to move the schematic.
    Move,
    /// The tool away, the area picked forgotten.
    PutAway,
    /// Name the area picked, to save it; with none picked, pick one.
    SaveArea,
    /// The tool's key, sneaking or not: takes it out, saves or puts it away.
    ToolKey(bool),
}

/// What the session asks of the game side, done after a tick, key or click.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum Request {
    /// Ask what to call the area's file (`screens::text_entry`).
    AskName,
    /// Save this NBT, gzipped, as a file by this name, then `Session::saved`.
    Save(String, Vec<u8>),
}

impl Action {
    /// The module's action button `setting` (`here`, `turn`, `select`...).
    pub fn of_button(setting: &str) -> Option<Self> {
        Some(match setting {
            "here" => Self::Here,
            "turn" => Self::Turn(1),
            "mirror" => Self::Mirror,
            "unload" => Self::Unload,
            "select" => Self::Select,
            "save-area" => Self::SaveArea,
            "move" => Self::Move,
            "stop-tool" => Self::PutAway,
            _ => return None,
        })
    }
}

/// The module's keys (`here-key`...), from their settings.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Default)]
pub struct Keys {
    pub tool: crate::input::Key,
    pub here: crate::input::Key,
    pub turn: crate::input::Key,
    pub mirror: crate::input::Key,
    pub nudge: crate::input::Key,
    pub raise: crate::input::Key,
    pub layer: crate::input::Key,
}

impl Keys {
    pub fn of(s: &Settings) -> Self {
        Self {
            tool: s.key("tool-key"),
            here: s.key("here-key"),
            turn: s.key("turn-key"),
            mirror: s.key("mirror-key"),
            nudge: s.key("nudge-key"),
            raise: s.key("raise-key"),
            layer: s.key("layer-key"),
        }
    }

    /// What pressing `key` does; sneaking reverses Turn, Nudge, Up and Layer.
    pub fn action(&self, key: crate::input::Key, sneaking: bool) -> Option<Action> {
        use crate::input::Key;
        if key == Key::None {
            return None;
        }
        let way = if sneaking { -1 } else { 1 };
        [
            (self.tool, Action::ToolKey(sneaking)),
            (self.here, Action::Here),
            (self.turn, Action::Turn(way)),
            (self.mirror, Action::Mirror),
            (self.nudge, Action::Nudge(sneaking)),
            (self.raise, Action::Raise(way)),
            (self.layer, Action::Layer(way)),
        ]
        .into_iter()
        .find(|(k, _)| *k == key)
        .map(|(_, a)| a)
    }
}

/// A schematic loaded and placed: what's worked out from it once, and again as it moves.
pub struct Loaded {
    pub schematic: Rc<Schematic>,
    pub placement: Placement,
    /// The game's state for each palette index, as the file has it; UNKNOWN where the game has none.
    base_states: Vec<u32>,
    /// `base_states` mirrored and turned as placed.
    pub states: Vec<u32>,
    pub materials: Materials,
    pub verifier: Verifier,
    /// Kinds of block the game doesn't have, left out.
    pub unknown_kinds: usize,
}

impl Loaded {
    pub fn new(schematic: Rc<Schematic>, placement: Placement, blocks: &dyn Blocks) -> Self {
        let mut unknown_kinds = 0;
        let base_states: Vec<u32> = schematic
            .palette
            .iter()
            .map(|spec| {
                if spec.is_nothing() {
                    return UNKNOWN;
                }
                let state = blocks.state(&spec.name, &spec.properties, schematic.data_version);
                if state == UNKNOWN {
                    unknown_kinds += 1;
                }
                state
            })
            .collect();
        let materials = Materials::new(&schematic, &base_states, blocks);
        let verifier = Verifier::new(&placement, base_states.len());
        let mut loaded = Self {
            states: base_states.clone(),
            schematic,
            placement,
            base_states,
            materials,
            verifier,
            unknown_kinds,
        };
        loaded.place(blocks);
        loaded
    }

    /// Works the states out again for how it's placed now, and starts comparing afresh.
    pub fn place(&mut self, blocks: &dyn Blocks) {
        let (mirror, turns) = (self.placement.mirror(), self.placement.turns());
        for (state, &base) in self.states.iter_mut().zip(&self.base_states) {
            *state = if base == UNKNOWN || blocks.is_air(base) {
                base
            } else {
                blocks.transform(base, mirror, turns)
            };
        }
        self.verifier = Verifier::new(&self.placement, self.states.len());
    }
}

/// A box to draw in the world: from block corner `min` to `max` (one past the last block), edges in
/// `argb`, faces filled in `fill` (0 for none).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct WorldBox {
    pub min: [i32; 3],
    pub max: [i32; 3],
    pub argb: u32,
    pub fill: u32,
}

#[derive(Default)]
pub struct Session {
    loaded: Option<Loaded>,
    /// The layer drawn, in world y, while Layers isn't All.
    layer: i32,
    /// Goes up whenever what the ghosts show might have changed everywhere.
    ghost_revision: u64,
    ticks: u64,
    /// The settings as last seen: a change to Ghosts or Layers is acted on.
    seen: Option<Look>,
    /// A file chosen in the chooser, loaded at the next tick.
    pending: Option<(String, Vec<u8>)>,
    /// Action buttons pressed in the module's page.
    queued: Vec<Action>,
    /// What the player is told, `Schematics: ...`.
    messages: Vec<String>,
    /// Goes up whenever what the HUD elements say might have changed.
    pub hud_revision: u64,
    /// Asked of the game side: set Layers to One layer (a layer key pressed while it's All).
    pub wants_one_layer: bool,
    /// The player's dimension at the last tick.
    dimension: Option<u64>,
    /// Whether the player is in another dimension than the schematic's, as of the last tick: it's
    /// drawn and checked only in its own.
    away: bool,
    tool: Tool,
    selection: Selection,
    /// The area being read to save, a part a tick.
    reader: Option<AreaReader>,
    /// The dimension `selection` and `reader` are in.
    tool_dimension: Option<u64>,
    /// The block a click would pick, while selecting (as of the last tick).
    aim: Option<[i32; 3]>,
    /// The name typed for the area's file, taken at the next tick.
    named: Option<String>,
    /// What the unread part of a finished area was, for the message once it's saved.
    left_out: u32,
    requests: Vec<Request>,
}

/// The first corner's box, the second's, and the box of the block a click would pick.
const FIRST_COLOR: u32 = 0xFF55_FF55;
const SECOND_COLOR: u32 = 0xFFFF_AA00;
const AIM_COLOR: u32 = 0xFFFF_FFFF;
/// Looking this far up or down, degrees, the tool moves the schematic up or down.
const STEEP: f32 = 45.0;

thread_local! {
    static SESSION: RefCell<Session> = RefCell::new(Session { ghost_revision: 1, ..Session::default() });
}

/// Runs `f` with the window's session; None while it's in use.
pub fn with<R>(f: impl FnOnce(&mut Session) -> R) -> Option<R> {
    SESSION.with(|s| s.try_borrow_mut().ok().map(|mut s| f(&mut s)))
}

/// The chooser picked `name`: loaded at the next tick.
pub fn choose(name: &str, bytes: Vec<u8>) {
    with(|s| s.pending = Some((name.to_owned(), bytes)));
}

/// Module `module`'s action button `setting` was pressed in its page (the client's actions);
/// false if it isn't Schematics'.
pub fn button(module: &str, setting: &str) -> bool {
    if module != super::ID {
        return false;
    }
    let Some(action) = Action::of_button(setting) else {
        return false;
    };
    with(|s| s.queued.push(action)).is_some()
}

/// Whether button `setting` takes the tool out: the menu then closes, to show the world.
pub fn opens_world(setting: &str) -> bool {
    match setting {
        "select" | "save-area" => true,
        "move" => with(|s| s.is_loaded()).unwrap_or(false),
        _ => false,
    }
}

/// Whether both corners of an area are picked, and it can be named and saved.
pub fn has_area() -> bool {
    with(|s| s.reader.is_none() && s.selection.fits()).unwrap_or(false)
}

/// The player named the area's file: read and saved from the next tick on.
pub fn name_area(typed: &str) {
    with(|s| s.named = Some(typed.to_owned()));
}

impl Session {
    pub fn tool(&self) -> Tool {
        self.tool
    }

    pub fn selection(&self) -> &Selection {
        &self.selection
    }

    /// The area being saved.
    pub fn reader(&self) -> Option<&AreaReader> {
        self.reader.as_ref()
    }

    /// What the game side is to do since the last call.
    pub fn take_requests(&mut self) -> Vec<Request> {
        std::mem::take(&mut self.requests)
    }

    fn take_out(&mut self, tool: Tool, player: Option<Player>) {
        let Some(player) = player else {
            self.say(lang::tr("Join a world first.").to_string());
            return;
        };
        if tool == Tool::Move {
            let Some(now) = &self.loaded else {
                return;
            };
            if !now.placement.is_in(player.dimension) {
                self.say(lang::tr("It's in another dimension: Place brings it here.").to_string());
                return;
            }
        }
        if self.reader.is_none() && self.tool_dimension != Some(player.dimension) {
            self.selection = Selection::default();
            self.tool_dimension = Some(player.dimension);
        }
        self.tool = tool;
        self.aim = None;
        self.hud_revision += 1;
    }

    /// Gives the mouse back to the game; an area picked is forgotten, a file being saved isn't.
    fn put_away(&mut self) {
        self.tool = Tool::None;
        self.selection = Selection::default();
        self.hud_revision += 1;
    }

    /// `put_away`, and the area being saved given up: the world it's in is gone, or the module is
    /// off.
    pub fn drop_tool(&mut self) {
        if self.tool != Tool::None || self.selection.corners != [None; 2] {
            self.put_away();
        }
        self.tool_dimension = None;
        self.named = None;
        if self.reader.take().is_some() {
            self.hud_revision += 1;
            self.say(lang::tr("Saving stopped: the area is out of sight.").to_string());
        }
    }

    /// An area picked, for other modules' tests.
    #[cfg(test)]
    pub fn select_for_test(&mut self, a: [i32; 3], b: [i32; 3]) {
        self.selection.corners = [Some(a), Some(b)];
    }

    fn ask_to_save(&mut self, player: Option<Player>) {
        if self.selection.bounds().is_none() {
            self.take_out(Tool::Select, player);
        } else if self.reader.is_some() {
            self.say(lang::tr("Still saving the last area.").to_string());
        } else if !self.selection.fits() {
            let size = self.selection.size_text();
            self.say(lang::format(
                "%s is too big to save: %s blocks at most.",
                &[&size, &tool::MAX_BLOCKS],
            ));
        } else {
            self.requests.push(Request::AskName);
        }
    }

    fn tool_key(&mut self, sneaking: bool, player: Option<Player>) {
        match self.tool {
            Tool::None if self.is_loaded() && !sneaking => self.take_out(Tool::Move, player),
            Tool::None => self.take_out(Tool::Select, player),
            Tool::Select if self.selection.bounds().is_some() && !sneaking => {
                self.ask_to_save(player);
            }
            Tool::Select | Tool::Move => self.put_away(),
        }
    }

    /// A click over the world, the right button's or the left's, with `looking_at` the block in
    /// view; true when the tool took it, and the game mustn't act on it.
    pub fn tool_click(
        &mut self,
        right: bool,
        sneaking: bool,
        looking_at: Option<[i32; 3]>,
        blocks: &dyn Blocks,
        player: Player,
        look: &Look,
    ) -> bool {
        match self.tool {
            Tool::None => return false,
            Tool::Select => {
                // The block looked at, else the one the player stands in.
                self.selection.corners[usize::from(right)] =
                    Some(looking_at.unwrap_or_else(|| player.block()));
                self.hud_revision += 1;
            }
            Tool::Move if self.away => {
                self.say(lang::tr("It's in another dimension: Place brings it here.").to_string());
            }
            Tool::Move => {
                let action = if sneaking {
                    Action::Turn(if right { 1 } else { -1 })
                } else if player.pitch.abs() > STEEP {
                    Action::Raise(if right == (player.pitch > 0.0) { -1 } else { 1 })
                } else {
                    Action::Nudge(!right)
                };
                self.act(action, blocks, Some(player), look);
            }
        }
        true
    }

    /// The block in view while selecting (None: the sky), each tick.
    pub fn aim(&mut self, looking_at: Option<[i32; 3]>, player: Player) {
        if self.tool == Tool::Select {
            self.aim = Some(looking_at.unwrap_or_else(|| player.block()));
        }
    }

    /// Starts reading the area once it's named, and reads on; the file goes to the game side once
    /// everything's read.
    fn save_area(&mut self, blocks: &dyn Blocks, millis: i64) {
        if let Some(typed) = self.named.take()
            && self.reader.is_none()
        {
            let name = tool::file_name(&typed, "schematic");
            self.reader = AreaReader::new(name, &self.selection, blocks.data_version());
            self.put_away();
        }
        let Some(mut reader) = self.reader.take() else {
            return;
        };
        self.hud_revision += 1;
        if !reader.read(blocks) {
            self.reader = Some(reader);
            return;
        }
        let name = reader.name.clone();
        self.left_out = reader.unloaded;
        let built = reader.build();
        if built.block_count() == 0 {
            self.say(lang::tr("There are no blocks between the corners.").to_string());
            return;
        }
        let nbt = super::litematic_writer::write(&built, millis);
        self.requests.push(Request::Save(name, nbt));
    }

    /// The game side saved the file (`Request::Save`) `name` as `file`, or couldn't.
    pub fn saved(&mut self, name: &str, file: Option<&str>) {
        let Some(file) = file else {
            self.say(lang::format("Couldn't save %s.", &[&name]));
            return;
        };
        let mut message = lang::format("Saved %s. Load it with Choose...", &[&file]);
        if self.left_out > 0 {
            message.push(' ');
            message.push_str(&lang::format(
                "%s blocks were too far away and are left out.",
                &[&self.left_out],
            ));
        }
        self.say(message);
    }

    /// The picked corners, the area between them, and the block a click would pick.
    fn tool_boxes(&self, look: &Look, out: &mut Vec<WorldBox>) {
        if self.tool != Tool::Select {
            return;
        }
        if let Some((min, max)) = self.selection.bounds() {
            out.push(WorldBox {
                min,
                max,
                argb: look.outline_color,
                // Edges only: a fill hides the build being picked.
                fill: 0,
            });
        }
        let [first, second] = self.selection.corners;
        for (at, argb) in [
            (first, FIRST_COLOR),
            (second, SECOND_COLOR),
            (self.aim, AIM_COLOR),
        ] {
            if let Some(min) = at {
                out.push(WorldBox {
                    min,
                    max: min.map(|v| v + 1),
                    argb,
                    fill: 0,
                });
            }
        }
    }

    pub fn loaded(&self) -> Option<&Loaded> {
        self.loaded.as_ref()
    }

    pub fn is_loaded(&self) -> bool {
        self.loaded.is_some()
    }

    /// The layer drawn, in world y.
    pub fn layer(&self) -> i32 {
        self.layer
    }

    /// What the player is to be told since the last call.
    pub fn take_messages(&mut self) -> Vec<String> {
        std::mem::take(&mut self.messages)
    }

    fn say(&mut self, text: String) {
        // The module's name, as Java's showMessage(name(), ...) titles it.
        self.messages.push(format!("{}: {text}", lang::tr(TITLE)));
    }

    fn changed(&mut self) {
        self.ghost_revision += 1;
        self.hud_revision += 1;
    }

    /// Reads `bytes`, the file `name`, and places it where the player stands.
    pub fn load(
        &mut self,
        name: &str,
        bytes: &[u8],
        inflate: Inflate,
        blocks: &dyn Blocks,
        player: Option<Player>,
    ) {
        let schematic = match formats::read(name, bytes, inflate) {
            Ok(s) => Rc::new(s),
            Err(e) => {
                self.say(lang::format("Couldn't load %s: %s", &[&name, &e]));
                return;
            }
        };
        let [x, y, z] = player.map_or([0, 64, 0], |p| p.block());
        let mut placement = Placement::new(schematic.clone(), x, y, z);
        placement.set_dimension(player.map(|p| p.dimension));
        let loaded = Loaded::new(schematic.clone(), placement, blocks);
        self.away = false;
        let [sx, sy, sz] = schematic.size;
        let mut message = lang::format(
            "%s, %s x %s x %s, placed where you stand.",
            &[&schematic.name, &sx, &sy, &sz],
        );
        match loaded.unknown_kinds {
            0 => {}
            1 => {
                message.push(' ');
                message.push_str(&lang::tr("1 block isn't in this version: left out."));
            }
            n => {
                message.push(' ');
                message.push_str(&lang::format(
                    "%s blocks aren't in this version: left out.",
                    &[&n],
                ));
            }
        }
        self.loaded = Some(loaded);
        self.layer = y;
        self.say(message);
        self.changed();
    }

    /// Does what a button or key asks.
    pub fn act(
        &mut self,
        action: Action,
        blocks: &dyn Blocks,
        player: Option<Player>,
        look: &Look,
    ) {
        match action {
            Action::Select => return self.take_out(Tool::Select, player),
            Action::Move => return self.take_out(Tool::Move, player),
            Action::PutAway => return self.put_away(),
            Action::SaveArea => return self.ask_to_save(player),
            Action::ToolKey(sneaking) => return self.tool_key(sneaking, player),
            _ => {}
        }
        let Some(now) = self.loaded.as_mut() else {
            return;
        };
        let p = &mut now.placement;
        match action {
            Action::Select
            | Action::Move
            | Action::PutAway
            | Action::SaveArea
            | Action::ToolKey(_) => return,
            Action::Here => {
                let Some(player) = player else {
                    return;
                };
                let [x, y, z] = player.block();
                p.move_to(x, y, z);
                p.set_dimension(Some(player.dimension));
                self.away = false;
            }
            Action::Nudge(back) => {
                let Some(player) = player else {
                    return;
                };
                // The nearest of north, east, south, west: heading clockwise from north.
                let heading = player.yaw + 180.0;
                let facing = ((heading / 90.0).round() as i32).rem_euclid(4);
                let step = if back { -1 } else { 1 };
                let dx = match facing {
                    1 => step,
                    3 => -step,
                    _ => 0,
                };
                let dz = match facing {
                    2 => step,
                    0 => -step,
                    _ => 0,
                };
                p.move_by(dx, 0, dz);
            }
            Action::Raise(by) => {
                p.move_by(0, by, 0);
                self.layer += by;
            }
            Action::Turn(by) => p.turn(by),
            Action::Mirror => p.set_mirror(match p.mirror() {
                Mirror::None => Mirror::X,
                Mirror::X => Mirror::Z,
                Mirror::Z => Mirror::None,
            }),
            Action::Layer(by) => {
                if look.layers == Layers::All {
                    self.wants_one_layer = true;
                }
                self.layer = clamp_layer(&now.placement, self.layer + by);
                self.changed();
                return;
            }
            Action::Unload => {
                self.loaded = None;
                if self.tool == Tool::Move {
                    self.put_away();
                }
                self.changed();
                return;
            }
        }
        // It moved, turned or mirrored: everything's worked out again.
        now.place(blocks);
        self.layer = clamp_layer(&now.placement, self.layer);
        self.changed();
    }

    /// The world changed under it (the player left it): what was found is forgotten, and looked
    /// for again.
    pub fn left_world(&mut self, blocks: &dyn Blocks) {
        self.drop_tool();
        if let Some(now) = self.loaded.as_mut() {
            now.place(blocks);
            self.changed();
        }
    }

    /// Once a tick: a chosen file loaded, buttons pressed done, the settings followed, the world
    /// compared, and the material list counted every half second. `millis` is the time since 1970,
    /// for a file saved.
    pub fn tick(
        &mut self,
        blocks: &dyn Blocks,
        player: Option<Player>,
        look: &Look,
        inflate: Inflate,
        millis: i64,
    ) {
        if let Some((name, bytes)) = self.pending.take() {
            self.load(&name, &bytes, inflate, blocks, player);
        }
        for action in std::mem::take(&mut self.queued) {
            self.act(action, blocks, player, look);
        }
        if let Some(seen) = self.seen
            && (seen.ghosts != look.ghosts
                || seen.layers != look.layers
                || seen.range != look.range)
        {
            if seen.layers != look.layers
                && look.layers != Layers::All
                && let (Some(now), Some(p)) = (&self.loaded, player)
            {
                // Start at the player's feet: the layer they're likely building.
                self.layer = clamp_layer(&now.placement, p.block()[1]);
            }
            self.changed();
        }
        self.seen = Some(*look);
        let dimension = player.map(|p| p.dimension);
        if dimension.is_some() && dimension != self.dimension {
            // Through a portal: the ghosts are made again, for none here or the schematic's there.
            self.changed();
        }
        self.dimension = dimension;
        if dimension.is_some() {
            if self.tool_dimension.is_some() && self.tool_dimension != dimension {
                // Through a portal: the same coordinates are another place there.
                self.drop_tool();
            }
            self.save_area(blocks, millis);
        }
        self.away =
            matches!((&self.loaded, dimension), (Some(now), Some(d)) if !now.placement.is_in(d));
        let (Some(now), Some(player)) = (self.loaded.as_mut(), player) else {
            return;
        };
        if self.away {
            return;
        }
        let world = verifier::World {
            placement: &now.placement,
            states: &now.states,
            blocks,
        };
        now.verifier.tick(&world, player.block(), look.range);
        self.ticks += 1;
        if self.ticks.is_multiple_of(MATERIAL_TICKS) {
            now.materials.refresh(&now.verifier);
            self.hud_revision += 1;
        }
    }

    /// Whether the player is in another dimension than the schematic's (as of the last tick).
    pub fn is_away(&self) -> bool {
        self.away
    }

    /// Whether world layer `y` is drawn.
    pub fn shows(&self, y: i32, look: &Look) -> bool {
        match look.layers {
            Layers::All => true,
            Layers::Below => y <= self.layer,
            Layers::One => y == self.layer,
        }
    }

    /// The box the ghosts are in: lowest corner, and one past the highest.
    pub fn ghost_bounds(&self) -> Option<([i32; 3], [i32; 3])> {
        self.loaded
            .as_ref()
            .map(|l| (l.placement.min(), l.placement.max()))
    }

    /// A number that changes whenever what `ghost_at` gives in section `section` might have.
    pub fn ghost_revision(&self, section: [i32; 3]) -> u64 {
        let local = self
            .loaded
            .as_ref()
            .and_then(|l| l.verifier.section(section[0], section[1], section[2]))
            .map_or(0, |s| s.revision & 0xFFFF_FFFF);
        self.ghost_revision << 32 | local
    }

    /// The state to draw a ghost of at `x, y, z`, if any. Called while a section is meshed.
    pub fn ghost_at(
        &self,
        x: i32,
        y: i32,
        z: i32,
        look: &Look,
        blocks: &dyn Blocks,
    ) -> Option<u32> {
        let now = self.loaded.as_ref()?;
        if self.away || look.ghosts == Ghosts::None || !self.shows(y, look) {
            return None;
        }
        let index = now.placement.index_at(x, y, z);
        let want = *now.states.get(index).filter(|_| index != 0)?;
        if want == UNKNOWN || blocks.is_air(want) {
            return None;
        }
        if look.ghosts == Ghosts::All {
            return Some(want);
        }
        let have = blocks.at(x, y, z);
        (have != UNKNOWN && blocks.is_air(have)).then_some(want)
    }

    /// The boxes to draw this frame round `camera`: the schematic's outline, and its wrong and
    /// extra blocks within range, nearest sections first, at most `MAX_BOXES`.
    pub fn boxes(&self, camera: [f64; 3], look: &Look, out: &mut Vec<WorldBox>) {
        out.clear();
        self.tool_boxes(look, out);
        let Some(now) = self.loaded.as_ref().filter(|_| !self.away) else {
            return;
        };
        if look.outline {
            out.push(WorldBox {
                min: now.placement.min(),
                max: now.placement.max(),
                argb: look.outline_color,
                fill: 0,
            });
        }
        if !look.highlight {
            return;
        }
        let c = camera.map(floor);
        let cs = c.map(|v| v >> 4);
        let reach = look.range;
        let reach_sq = i64::from(reach) * i64::from(reach);
        let rings = (reach >> 4) + 1;
        let v = &now.verifier;
        // Ring by ring outward, so the cap leaves out the farthest.
        for ring in 0..=rings {
            for sy in cs[1] - ring..=cs[1] + ring {
                for sz in cs[2] - ring..=cs[2] + ring {
                    for sx in cs[0] - ring..=cs[0] + ring {
                        if out.len() >= MAX_BOXES {
                            return;
                        }
                        let edge = (sx - cs[0])
                            .abs()
                            .max((sy - cs[1]).abs())
                            .max((sz - cs[2]).abs());
                        if edge != ring {
                            continue;
                        }
                        let Some(section) = v.section(sx, sy, sz) else {
                            continue;
                        };
                        for &issue in section.issues() {
                            if out.len() >= MAX_BOXES {
                                return;
                            }
                            let at = (issue >> 3) as i32;
                            let x = (sx << 4) | (at & 15);
                            let y = (sy << 4) | (at >> 8);
                            let z = (sz << 4) | ((at >> 4) & 15);
                            let d = [x - c[0], y - c[1], z - c[2]].map(i64::from);
                            if !self.shows(y, look)
                                || d[0] * d[0] + d[1] * d[1] + d[2] * d[2] > reach_sq
                            {
                                continue;
                            }
                            let rgb = match issue & 7 {
                                verifier::WRONG_BLOCK => look.wrong_color,
                                verifier::WRONG_STATE => look.state_color,
                                _ => look.extra_color,
                            } & 0x00FF_FFFF;
                            out.push(WorldBox {
                                min: [x, y, z],
                                max: [x + 1, y + 1, z + 1],
                                argb: 0xFF00_0000 | rgb,
                                fill: 0x4000_0000 | rgb,
                            });
                        }
                    }
                }
            }
        }
    }
}

fn clamp_layer(p: &Placement, y: i32) -> i32 {
    y.clamp(p.min()[1], p.max()[1] - 1)
}

#[cfg(test)]
mod tests {
    use super::super::fake::FakeBlocks;
    use super::super::formats::fixtures::sponge;
    use super::super::nbt::write::stored_inflate;
    use super::*;

    /// A Sponge schematic 3 x 2 x 1: stone, stone and stairs facing north along the bottom; air,
    /// air and glass on top.
    pub fn tower() -> Vec<u8> {
        sponge(
            3,
            [3, 2, 1],
            &[
                ("minecraft:air", 0),
                ("minecraft:stone", 1),
                ("minecraft:oak_stairs[facing=north]", 2),
                ("minecraft:glass", 3),
            ],
            &[1, 1, 2, 0, 0, 3],
        )
    }

    const PLAYER: Player = Player {
        pos: [100.5, 64.0, 200.5],
        yaw: 0.0,
        pitch: 0.0,
        dimension: 1,
    };

    fn loaded(blocks: &FakeBlocks) -> Session {
        let mut s = Session {
            ghost_revision: 1,
            ..Session::default()
        };
        s.load(
            "tower.schem",
            &tower(),
            stored_inflate,
            blocks,
            Some(PLAYER),
        );
        s
    }

    /// Every ghost in the box, as `name at x,y,z`.
    fn ghosts(s: &Session, look: &Look, blocks: &FakeBlocks) -> Vec<String> {
        let (lo, hi) = s.ghost_bounds().unwrap();
        let mut out = Vec::new();
        for y in lo[1]..hi[1] {
            for z in lo[2]..hi[2] {
                for x in lo[0]..hi[0] {
                    if let Some(state) = s.ghost_at(x, y, z, look, blocks) {
                        out.push(format!("{} at {x},{y},{z}", blocks.text(state)));
                    }
                }
            }
        }
        out
    }

    fn ticks(s: &mut Session, n: u64, blocks: &FakeBlocks, look: &Look) {
        for _ in 0..n {
            s.tick(blocks, Some(PLAYER), look, stored_inflate, 0);
        }
    }

    #[test]
    fn choosing_a_file_loads_it_where_the_player_stands() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        assert_eq!(
            s.take_messages(),
            ["Schematics: tower, 3 x 2 x 1, placed where you stand."]
        );
        let look = Look::default();
        assert_eq!(
            ghosts(&s, &look, &blocks),
            [
                "minecraft:stone at 100,64,200",
                "minecraft:stone at 101,64,200",
                "minecraft:oak_stairs[facing=north] at 102,64,200",
                "minecraft:glass at 102,65,200",
            ]
        );
        let mut boxes = Vec::new();
        s.boxes([100.0, 64.0, 200.0], &look, &mut boxes);
        assert_eq!(
            boxes,
            [WorldBox {
                min: [100, 64, 200],
                max: [103, 66, 201],
                argb: 0xFF55AAFF,
                fill: 0
            }]
        );
    }

    #[test]
    fn it_stays_in_the_dimension_it_was_placed_in() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look::default();
        let nether = Player {
            dimension: dimension_key("minecraft:the_nether"),
            ..PLAYER
        };
        s.tick(&blocks, Some(nether), &look, stored_inflate, 0);
        assert!(s.is_away());
        assert!(ghosts(&s, &look, &blocks).is_empty());
        let mut boxes = Vec::new();
        s.boxes([100.0, 64.0, 200.0], &look, &mut boxes);
        assert!(boxes.is_empty());

        s.tick(&blocks, Some(PLAYER), &look, stored_inflate, 0);
        assert!(!s.is_away());
        assert_eq!(ghosts(&s, &look, &blocks).len(), 4);

        // Placed again where the player stands, it moves to their dimension.
        s.tick(&blocks, Some(nether), &look, stored_inflate, 0);
        s.act(Action::Here, &blocks, Some(nether), &look);
        assert!(!s.is_away());
        assert_eq!(ghosts(&s, &look, &blocks).len(), 4);
        assert_eq!(
            &*where_placed(Some(dimension_key("minecraft:overworld"))),
            "In the Overworld"
        );
    }

    #[test]
    fn built_blocks_stop_being_ghosts_and_wrong_ones_are_boxed() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look {
            outline: false,
            ..Look::default()
        };
        blocks.set(100, 64, 200, "minecraft:stone");
        blocks.set(101, 64, 200, "minecraft:dirt");
        blocks.set(102, 64, 200, "minecraft:oak_stairs[facing=south]");
        blocks.set(100, 65, 200, "minecraft:torch");
        ticks(&mut s, verifier::NEAR_TICKS + 1, &blocks, &look);
        assert_eq!(
            ghosts(&s, &look, &blocks),
            ["minecraft:glass at 102,65,200"]
        );
        let mut boxes = Vec::new();
        s.boxes([100.0, 64.0, 200.0], &look, &mut boxes);
        let drawn: Vec<([i32; 3], u32)> = boxes.iter().map(|b| (b.min, b.argb)).collect();
        assert_eq!(
            drawn,
            [
                ([101, 64, 200], 0xFFFF3333),
                ([102, 64, 200], 0xFFFFAA00),
                ([100, 65, 200], 0xFFFF55FF)
            ]
        );
        s.boxes(
            [100.0, 64.0, 200.0],
            &Look {
                highlight: false,
                ..look
            },
            &mut boxes,
        );
        assert!(boxes.is_empty());
    }

    #[test]
    fn turning_moves_the_ghosts_round_its_corner() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look::default();
        s.act(Action::Turn(1), &blocks, Some(PLAYER), &look);
        // Turned clockwise, the row that ran east now runs south, and the stairs face east.
        let g = ghosts(&s, &look, &blocks);
        assert!(g.contains(&"minecraft:stone at 100,64,200".to_owned()));
        assert!(g.contains(&"minecraft:stone at 100,64,201".to_owned()));
        assert!(
            g.contains(&"minecraft:oak_stairs[facing=east] at 100,64,202".to_owned()),
            "{g:?}"
        );
        assert_eq!(s.ghost_bounds(), Some(([100, 64, 200], [101, 66, 203])));
        s.act(Action::Mirror, &blocks, Some(PLAYER), &look);
        assert_eq!(s.loaded().unwrap().placement.mirror(), Mirror::X);
        s.act(Action::Unload, &blocks, Some(PLAYER), &look);
        assert!(!s.is_loaded());
    }

    #[test]
    fn keys_nudge_the_way_the_player_faces_and_layers_follow() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look::default();
        // Yaw 0 faces south (+z); 90 west (-x).
        s.act(Action::Nudge(false), &blocks, Some(PLAYER), &look);
        assert_eq!(s.loaded().unwrap().placement.min(), [100, 64, 201]);
        s.act(
            Action::Nudge(true),
            &blocks,
            Some(Player {
                yaw: 90.0,
                ..PLAYER
            }),
            &look,
        );
        assert_eq!(s.loaded().unwrap().placement.min(), [101, 64, 201]);
        s.act(Action::Raise(2), &blocks, Some(PLAYER), &look);
        assert_eq!(s.loaded().unwrap().placement.min(), [101, 66, 201]);
        // A layer key while All: One layer is asked for, the layer stays in the box.
        s.act(Action::Layer(5), &blocks, Some(PLAYER), &look);
        assert!(s.wants_one_layer);
        assert_eq!(s.layer(), 67);
        let one = Look {
            layers: Layers::One,
            ..look
        };
        assert!(s.shows(67, &one) && !s.shows(66, &one));
        let keys = Keys {
            turn: crate::input::Key::from_name("key.keyboard.r"),
            ..Keys::default()
        };
        assert_eq!(
            keys.action(crate::input::Key::from_name("key.keyboard.r"), true),
            Some(Action::Turn(-1))
        );
        assert_eq!(keys.action(crate::input::Key::None, false), None);
    }

    /// Stone and stairs in a 3 x 2 x 1 area, the rest of it air, its corners picked.
    fn pick_build(s: &mut Session, blocks: &FakeBlocks, look: &Look) {
        blocks.set(10, 70, 5, "minecraft:stone");
        blocks.set(12, 71, 5, "minecraft:oak_stairs[facing=north,half=top]");
        s.act(Action::Select, blocks, Some(PLAYER), look);
        // The corners in any order.
        assert!(s.tool_click(false, false, Some([12, 70, 5]), blocks, PLAYER, look));
        assert!(s.tool_click(true, false, Some([10, 71, 5]), blocks, PLAYER, look));
    }

    #[test]
    fn an_area_is_picked_named_and_saved_as_a_file_that_loads_again() {
        let blocks = FakeBlocks::default();
        let mut s = Session::default();
        let look = Look::default();
        pick_build(&mut s, &blocks, &look);
        s.aim(None, PLAYER);
        let mut boxes = Vec::new();
        s.boxes([0.0; 3], &look, &mut boxes);
        let mins: Vec<_> = boxes.iter().map(|b| (b.min, b.max)).collect();
        assert_eq!(
            mins,
            [
                ([10, 70, 5], [13, 72, 6]),
                ([12, 70, 5], [13, 71, 6]),
                ([10, 71, 5], [11, 72, 6]),
                ([100, 64, 200], [101, 65, 201]),
            ]
        );
        s.act(Action::ToolKey(false), &blocks, Some(PLAYER), &look);
        assert_eq!(s.take_requests(), [Request::AskName]);
        s.named = Some(" My/castle. ".into());
        ticks(&mut s, 1, &blocks, &look);
        assert_eq!(s.tool(), Tool::None);
        let requests = s.take_requests();
        let [Request::Save(name, nbt)] = &requests[..] else {
            panic!("{requests:?}");
        };
        assert_eq!(name, "My_castle");
        let read = formats::read("x", nbt, stored_inflate).unwrap();
        assert_eq!((read.name.as_str(), read.size), ("My_castle", [3, 2, 1]));
        assert_eq!((read.block_count(), read.data_version), (2, 5000));
        assert_eq!(
            read.palette[read.at(0, 0, 0)].to_string(),
            "minecraft:stone"
        );
        assert!(read.palette[read.at(1, 0, 0)].is_air());
        assert_eq!(
            read.palette[read.at(2, 1, 0)].to_string(),
            "minecraft:oak_stairs[facing=north,half=top]"
        );
        s.saved("My_castle", Some("My_castle.litematic"));
        s.saved("My_castle", None);
        assert_eq!(
            s.take_messages(),
            [
                "Schematics: Saved My_castle.litematic. Load it with Choose...",
                "Schematics: Couldn't save My_castle."
            ]
        );
    }

    #[test]
    fn a_big_area_is_read_over_ticks_and_what_cant_be_saved_says_why() {
        let blocks = FakeBlocks::default();
        let mut s = Session::default();
        let look = Look::default();
        for i in 0..40 {
            blocks.set(i, 64, i % 7, &format!("minecraft:kind_{i}"));
        }
        let pick = |s: &mut Session, a, b| {
            s.act(Action::Select, &blocks, Some(PLAYER), &look);
            s.tool_click(false, false, Some(a), &blocks, PLAYER, &look);
            s.tool_click(true, false, Some(b), &blocks, PLAYER, &look);
        };
        pick(&mut s, [0, 64, 0], [63, 95, 63]);
        s.named = Some("big".into());
        ticks(&mut s, 1, &blocks, &look);
        assert_eq!(s.reader().unwrap().percent(), 50);
        ticks(&mut s, 1, &blocks, &look);
        let requests = s.take_requests();
        let [Request::Save(_, nbt)] = &requests[..] else {
            panic!("not saved");
        };
        let read = formats::read("x", nbt, stored_inflate).unwrap();
        assert_eq!(read.block_count(), 40);
        for i in 0..40 {
            assert_eq!(
                read.palette[read.at(i, 0, i % 7)].name,
                format!("minecraft:kind_{i}")
            );
        }

        pick(&mut s, [0, 0, 0], [200, 200, 200]);
        s.act(Action::SaveArea, &blocks, Some(PLAYER), &look);
        pick(&mut s, [500, 0, 0], [501, 0, 0]);
        s.named = Some("air".into());
        ticks(&mut s, 1, &blocks, &look);
        pick(&mut s, [0, 64, 0], [63, 95, 63]);
        s.named = Some("gone".into());
        ticks(&mut s, 1, &blocks, &look);
        s.left_world(&blocks);
        s.act(Action::Select, &blocks, None, &look);
        assert!(s.take_requests().is_empty());
        assert_eq!(
            s.take_messages(),
            [
                "Schematics: 201 x 201 x 201 is too big to save: 4194304 blocks at most.",
                "Schematics: There are no blocks between the corners.",
                "Schematics: Saving stopped: the area is out of sight.",
                "Schematics: Join a world first.",
            ]
        );
    }

    #[test]
    fn the_mouse_moves_and_turns_the_schematic() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look::default();
        assert!(!s.tool_click(true, false, None, &blocks, PLAYER, &look));
        s.act(Action::ToolKey(false), &blocks, Some(PLAYER), &look);
        assert_eq!(s.tool(), Tool::Move);
        let at = |s: &Session| s.loaded().unwrap().placement.min();
        // Yaw 0 faces south (+z).
        s.tool_click(true, false, None, &blocks, PLAYER, &look);
        assert_eq!(at(&s), [100, 64, 201]);
        s.tool_click(false, false, None, &blocks, PLAYER, &look);
        assert_eq!(at(&s), [100, 64, 200]);
        let down = Player {
            pitch: 80.0,
            ..PLAYER
        };
        s.tool_click(false, false, None, &blocks, down, &look);
        assert_eq!(at(&s), [100, 65, 200]);
        s.tool_click(true, false, None, &blocks, down, &look);
        assert_eq!(at(&s), [100, 64, 200]);
        s.tool_click(false, true, None, &blocks, PLAYER, &look);
        assert_eq!(s.loaded().unwrap().placement.turns(), 3);
        s.tool_click(true, true, None, &blocks, PLAYER, &look);
        assert_eq!(s.loaded().unwrap().placement.turns(), 0);
        s.act(Action::Unload, &blocks, Some(PLAYER), &look);
        assert_eq!(s.tool(), Tool::None);
        // With nothing loaded, or sneaking, the key selects; again puts it away.
        s.act(Action::ToolKey(false), &blocks, Some(PLAYER), &look);
        assert_eq!(s.tool(), Tool::Select);
        s.act(Action::ToolKey(false), &blocks, Some(PLAYER), &look);
        assert_eq!(s.tool(), Tool::None);
    }

    #[test]
    fn the_material_list_counts_whats_left() {
        let blocks = FakeBlocks::default();
        let mut s = loaded(&blocks);
        let look = Look::default();
        ticks(&mut s, MATERIAL_TICKS, &blocks, &look);
        let m = &s.loaded().unwrap().materials;
        assert_eq!(m.kinds_needed(), 3);
        blocks.set(100, 64, 200, "minecraft:stone");
        blocks.set(101, 64, 200, "minecraft:stone");
        ticks(&mut s, MATERIAL_TICKS, &blocks, &look);
        let l = s.loaded().unwrap();
        assert_eq!(l.materials.kinds_needed(), 2);
        assert_eq!(l.verifier.right(), 2);
        assert_eq!(l.schematic.block_count(), 4);
    }

    #[test]
    fn a_broken_file_says_why_and_buttons_queue() {
        let blocks = FakeBlocks::default();
        let mut s = Session::default();
        s.load("junk.schem", b"junk", stored_inflate, &blocks, Some(PLAYER));
        assert_eq!(
            s.take_messages(),
            ["Schematics: Couldn't load junk.schem: Not a schematic, or a broken one"]
        );
        assert!(
            button("schematics", "turn")
                && !button("schematics", "choose")
                && !button("zoom", "turn")
        );
        assert_eq!(Action::of_button("unload"), Some(Action::Unload));
    }
}
