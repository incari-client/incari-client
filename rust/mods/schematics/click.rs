// A mouse button before the game hears it: the tool's clicks aren't the game's.
fn incari_schematics_click(game: &mut crate::game::Game<'_>, button: i32, pressed: bool, canceled: &mut bool) {
    if crate::game::incari_schematics_world::click(game, button, pressed) {
        *canceled = true;
    }
}
