package incari.client.modules;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.List;
import net.minecraft.client.renderer.FirstPersonHandsAndItemsRenderer;
import org.junit.jupiter.api.Test;

/**
 * Where the held item hooks sit in the game's renderer. Its crossbow branch and its branch for every
 * other item read alike, so a patch moved to a new release can land in the wrong one and still
 * compile: 26.4's did, and Short Items and 1.7 Animations then changed crossbows only.
 */
class HeldItemHooksTest {

    @Test
    void everyItemDrawnGoesThroughBeforeItem() throws IOException {
        List<String> calls = calls("submitArmWithItem").stream()
                .filter(call -> call.equals("ModuleHands.beforeItem") || call.equals("ItemStackRenderState.submit"))
                .toList();
        assertThat(calls)
                .as("a crossbow, then any other item")
                .containsExactly(
                        "ModuleHands.beforeItem",
                        "ItemStackRenderState.submit",
                        "ModuleHands.beforeItem",
                        "ItemStackRenderState.submit");
    }

    @Test
    void theBlockHitSwingsItemsInUseNotCrossbows() throws IOException {
        List<String> calls = calls("submitArmWithItem");
        assertThat(calls).containsOnlyOnce("ModuleHands.swingWhileUsing");
        assertThat(calls.indexOf("ModuleHands.swingWhileUsing"))
                .isBetween(calls.indexOf("ItemStackRenderState.submit"), calls.indexOf("ModuleHands.legacyBlock"));
    }

    /** The calls a method of the game's hand renderer makes, in order, as {@code Class.method}. */
    private static List<String> calls(String method) throws IOException {
        try (InputStream in =
                FirstPersonHandsAndItemsRenderer.class.getResourceAsStream("FirstPersonHandsAndItemsRenderer.class")) {
            assertThat(in).isNotNull();
            MethodModel model = ClassFile.of().parse(in.readAllBytes()).methods().stream()
                    .filter(m -> m.methodName().equalsString(method))
                    .findFirst()
                    .orElseThrow();
            return model.code()
                    .orElseThrow()
                    .elementStream()
                    .filter(InvokeInstruction.class::isInstance)
                    .map(InvokeInstruction.class::cast)
                    .map(call -> {
                        String owner = call.owner().asInternalName();
                        return owner.substring(owner.lastIndexOf('/') + 1) + "."
                                + call.name().stringValue();
                    })
                    .toList();
        }
    }
}
