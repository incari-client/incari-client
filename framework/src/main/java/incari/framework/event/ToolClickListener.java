package incari.framework.event;

/** Receives {@link Events#TOOL_CLICK}. */
@FunctionalInterface
public interface ToolClickListener {

    /**
     * A mouse button went down over the game, with no screen open.
     *
     * @param button as {@link ClickListener#onClick}'s
     * @return true to take the press: the game doesn't break, hit or place anything with it
     */
    boolean onToolClick(int button);
}
