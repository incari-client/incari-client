//! A line of text a module asks for (TextEntryScreen.java, `Game.askText`): a title, what to type, a
//! field and Done. Enter is Done, Escape cancels. Schematics names a saved area's file with it.
use crate::input::keys;
use crate::lang::tr;
use crate::panels;
use crate::screen::{Cx, Go, Screen};
use crate::theme::CONTROL_HEIGHT;
use crate::ui;

const PADDING: f32 = 12.0;
const MAX_WIDTH: f32 = 300.0;
const MAX_LENGTH: usize = 256;
const LINE: f32 = 10.0;
const GAP: f32 = 6.0;

pub struct TextEntry {
    title: String,
    prompt: String,
    text: String,
    entered: fn(&str),
    /// Whether the field has been given the keys.
    focused: bool,
}

/// The prompt for a selected area's file name.
pub fn name_area() -> Box<dyn Screen> {
    Box::new(TextEntry::new(
        &tr("Save the area"),
        &tr("What to call the file. Entities and what chests hold aren't saved."),
        &tr("My build"),
        crate::schematic::session::name_area,
    ))
}

/// The screen an action button opens: Schematics' Save..., once an area is picked.
pub fn for_action(module: &str, setting: &str) -> Option<Box<dyn Screen>> {
    (module == crate::schematic::ID
        && setting == "save-area"
        && crate::schematic::session::has_area())
    .then(name_area)
}

impl TextEntry {
    pub fn new(title: &str, prompt: &str, initial: &str, entered: fn(&str)) -> Self {
        Self {
            title: title.to_owned(),
            prompt: prompt.to_owned(),
            text: initial.to_owned(),
            entered,
            focused: false,
        }
    }
}

impl Screen for TextEntry {
    fn draw(&mut self, cx: &mut Cx) {
        let [w, h] = cx.size;
        let pw = (w - 16.0).min(MAX_WIDTH).floor();
        let inner = pw - 2.0 * PADDING;
        let prompt = cx.p.wrap(&self.prompt, inner, 3);
        let ph = 2.0 * PADDING
            + 9.0
            + GAP
            + prompt.len() as f32 * LINE
            + GAP
            + 2.0 * CONTROL_HEIGHT
            + GAP;
        let (px, py) = (((w - pw) / 2.0).floor(), ((h - ph) / 2.0).floor());
        panels::panel(cx.p, px, py, pw, ph, 1.0);
        let th = cx.p.theme;
        let left = px + PADDING;
        let mut y = py + PADDING;
        cx.p.text(&self.title, left, y, th.text, false);
        y += 9.0 + GAP;
        for line in &prompt {
            cx.p.text(line, left, y, th.muted, false);
            y += LINE;
        }
        y += GAP;
        let id = ui::id("text-entry", 0);
        if !self.focused {
            self.focused = true;
            cx.ui.focus = Some(id);
            cx.ui.caret = self.text.chars().count();
        }
        // Enter is the field's too: read before it lets go of it.
        let enter = cx.ui.key(keys::ENTER) || cx.ui.key(keys::KEYPAD_ENTER);
        ui::text_field(
            cx.p,
            cx.ui,
            id,
            [left, y, inner, CONTROL_HEIGHT],
            &mut self.text,
            "",
            MAX_LENGTH,
        );
        y += CONTROL_HEIGHT + GAP;
        let half = ((inner - GAP) / 2.0).floor();
        let [cancel, done] = ["gui.cancel", "gui.done"].map(|k| cx.host.translate(k));
        if ui::button(cx.p, cx.ui, [left, y, half, CONTROL_HEIGHT], &cancel, true) {
            cx.go(Go::Back);
        }
        let at = [left + half + GAP, y, half, CONTROL_HEIGHT];
        if ui::button(cx.p, cx.ui, at, &done, true) || enter {
            (self.entered)(&self.text);
            cx.go(Go::Back);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn only_a_picked_areas_save_opens_it() {
        use crate::schematic::session;
        assert!(for_action("schematics", "save-area").is_none());
        session::with(|s| s.select_for_test([0, 0, 0], [3, 3, 3]));
        assert!(for_action("schematics", "save-area").is_some());
        assert!(for_action("schematics", "select").is_none());
        assert!(for_action("zoom", "save-area").is_none());
    }
}
