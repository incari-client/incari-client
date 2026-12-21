//! Writes a schematic as a `.litematic` (ADR 0066) of one region, as `formats` reads it
//! (LitematicWriter.java). The palette starts with air, as real files' do; where the schematic wants
//! nothing is air too. Blocks only: no entities, and none of what a chest or a sign holds.
use super::data::Schematic;
use super::nbt::{Compound, Tag, write};
use super::packed::{Packed, bits_for};
use super::spec::BlockSpec;

pub const EXTENSION: &str = ".litematic";
/// The format's version for files since 1.18; later ones differ only in how items are kept.
const VERSION: i32 = 6;

fn compound<const N: usize>(fields: [(&str, Tag); N]) -> Tag {
    Tag::Compound(Compound(fields.map(|(k, v)| (k.to_owned(), v)).into()))
}

fn xyz([x, y, z]: [i32; 3]) -> Tag {
    compound([("x", Tag::Int(x)), ("y", Tag::Int(y)), ("z", Tag::Int(z))])
}

fn palette_entry(spec: &BlockSpec) -> Tag {
    let mut entry = vec![("Name".to_owned(), Tag::String(spec.name.clone()))];
    if !spec.properties.is_empty() {
        let properties = spec
            .properties
            .iter()
            .map(|(k, v)| (k.clone(), Tag::String(v.clone())))
            .collect();
        entry.push(("Properties".to_owned(), Tag::Compound(Compound(properties))));
    }
    Tag::Compound(Compound(entry))
}

/// `schematic`'s NBT, made at `millis` (since 1970); the file is this gzipped.
pub fn write(schematic: &Schematic, millis: i64) -> Vec<u8> {
    let air = BlockSpec::of("air", Vec::new());
    let mut palette = vec![palette_entry(&air)];
    let indices: Vec<u32> = schematic
        .palette
        .iter()
        .map(|spec| {
            if spec.is_nothing() || *spec == air {
                return 0;
            }
            palette.push(palette_entry(spec));
            palette.len() as u32 - 1
        })
        .collect();
    let [sx, sy, sz] = schematic.size;
    let volume = sx * sy * sz;
    let mut blocks = Packed::zeros(bits_for(palette.len(), 2), volume as usize);
    let mut at = 0;
    for y in 0..sy {
        for z in 0..sz {
            for x in 0..sx {
                blocks.set(at, indices[schematic.at(x, y, z)]);
                at += 1;
            }
        }
    }
    let empty = || Tag::List(Vec::new());
    let region = compound([
        ("Position", xyz([0; 3])),
        ("Size", xyz(schematic.size)),
        ("BlockStatePalette", Tag::List(palette)),
        (
            "BlockStates",
            Tag::Longs(blocks.words().iter().map(|&w| w as i64).collect()),
        ),
        ("TileEntities", empty()),
        ("Entities", empty()),
        ("PendingBlockTicks", empty()),
        ("PendingFluidTicks", empty()),
    ]);
    let metadata = compound([
        ("Name", Tag::String(schematic.name.clone())),
        ("Author", Tag::String(schematic.author.clone())),
        ("Description", Tag::String(String::new())),
        ("RegionCount", Tag::Int(1)),
        ("TotalVolume", Tag::Int(volume)),
        ("TotalBlocks", Tag::Int(schematic.block_count() as i32)),
        ("TimeCreated", Tag::Long(millis)),
        ("TimeModified", Tag::Long(millis)),
        ("EnclosingSize", xyz(schematic.size)),
    ]);
    let regions = compound([(schematic.name.as_str(), region)]);
    let Tag::Compound(root) = compound([
        ("Version", Tag::Int(VERSION)),
        ("SubVersion", Tag::Int(1)),
        ("MinecraftDataVersion", Tag::Int(schematic.data_version)),
        ("Metadata", metadata),
        ("Regions", regions),
    ]) else {
        unreachable!("a compound is one")
    };
    write::file(&root)
}
