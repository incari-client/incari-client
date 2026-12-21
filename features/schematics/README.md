# schematics: Schematics

A structure from a file, placed in the world as see-through ghost blocks to build by. Move, turn and
mirror it where it stands; what's still missing shows as ghosts, wrong blocks as boxes, and a list
says what's left to place. Its tool also saves a build of your own as a file. Written clean-room ([ADR 0066](../../docs/adr/0066-schematics-clean-room.md)):
reads Litematica's files, but none of its code.

- **Files:** `.litematic` (every region, merged into one box), Sponge `.schem` versions 1 to 3
  (WorldEdit, Axiom), and the game's structure `.nbt`. Pre-1.13 MCEdit `.schematic` files are
  refused with a message. Files live in the game directory's `schematics` folder; the chooser opens
  it (in the browser: the file picker, or drop files on the window).
- **Old versions:** a block state this version can't read is upgraded with the game's data fixer
  (built only then, in the browser). A block the game doesn't have is left out, and the load says
  how many.
- **Placing:** it's loaded with its lowest corner where you stand, in your dimension. Turning and
  mirroring keep that corner; the blocks turn with it. In another dimension it isn't drawn or
  checked, and the panel says where it is; Place moves it to yours.
- **Saving a build:** *Save a build → Select area* (or the Tool key, B) takes the tool out: left click
  picks one corner, right click the other, on any block up to 96 away, or where you stand if you look
  at the sky. The Tool key then asks for a name and saves a `.litematic` in the `schematics` folder,
  where the chooser lists it (the browser downloads it too). Up to 4,194,304 blocks, 65,536 read a
  tick. Not saved: entities, what chests and signs hold, chunks the client hasn't loaded (the
  message counts their blocks).
- **Moving it:** with one loaded, *Move and turn → Start* (or the Tool key) gives it the mouse: right
  click pushes it a block the way you look, up and down too, left click pulls it back; sneaking,
  they turn it right and left. The Tool key ends it.
- **The tool's clicks** never reach the game (`Events.TOOL_CLICK`), and a panel on the left says what
  they do. It goes away when you leave the world or the dimension, or turn the module off.
- **Checking:** the world is compared a 16-block section at a time, 8192 blocks a tick at most:
  where you build every few ticks, what's in range every two seconds, the rest in turn. Chunks the
  client hasn't loaded count as nothing yet.
- **Not in this version:** easy-place, editing schematics, saving other formats, several
  schematics at once, keeping the placement across restarts.

| Setting | Kind | Default |
| --- | --- | --- |
| Schematic | button: Choose... | |
| Save a build / Selected area | buttons: Select area, then Save... | |
| Move and turn | button, once one is loaded | |
| Schematic tool | button: Put away, while it's out | |
| Place / Turn / Mirror / Unload | buttons, once one is loaded | |
| Ghosts | Missing blocks, Every block, None | Missing blocks |
| Ghost opacity | 10-90% | 45% |
| Range | 16-128 blocks | 48 |
| Layers | All, Up to a layer, One layer | All |
| Show its box / Box color | on/off, color | on, `#55AAFF` |
| Mark wrong blocks | on/off | on |
| Wrong block / Wrong way / Extra block | colors | `#FF3333`, `#FFAA00`, `#FF55FF` |
| Tool key | keybind (sneak: always select; with an area picked, cancel) | B |
| Place here, Turn, Mirror, Nudge, Up, Layer keys | keybinds (sneak reverses Turn, Nudge, Up, Layer) | unbound |

HUD: **Schematic tool** (what the mouse does, while the tool is out), **Schematic** (name, blocks placed, problems, where it is) and **Material list** (items still
needed, most first; green when you carry enough).

```sh
./gradlew :features:schematics:check
```
