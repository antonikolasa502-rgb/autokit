package pl.autokit;

import com.mojang.blaze3d.platform.InputConstants;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenKeyboardEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

public class AutoKit implements ClientModInitializer {
    // Ustawienia. Sloty liczone od 0, od lewej do prawej, od góry.
    private static final long INTERVAL_MS = 5 * 60 * 1000;
    private static final long TIMEOUT_MS = 10_000;
    private static final int BEDROCK_SLOT = 31;
    private static final int CUBE_SLOT = 5;
    private static final int DELAY_TICKS = 10; // pół sekundy między kliknięciami

    private enum Step { IDLE, KITS, PREVIEW, TAKE_CUBE, TAKE_CHEQUE, CLOSE }

    private KeyMapping key;
    private boolean enabled;
    private Step step = Step.IDLE;
    private long nextRun;
    private long deadline;
    private int delay;

    @Override
    public void onInitializeClient() {
        key = KeyBindingHelper.registerKeyBinding(new KeyMapping(
                "key.autokit.toggle", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_I, "category.autokit"));
        ClientTickEvents.END_CLIENT_TICK.register(this::tick);
        // "I" działa też, gdy mod ma właśnie otwarte okno zestawów
        ScreenEvents.AFTER_INIT.register((client, screen, w, h) ->
                ScreenKeyboardEvents.afterKeyPress(screen).register((s, keyCode, scanCode, modifiers) -> {
                    if (enabled && step != Step.IDLE && s instanceof AbstractContainerScreen<?>
                            && key.matches(keyCode, scanCode)) {
                        enabled = false;
                        step = Step.IDLE;
                        say(client, "wyłączony");
                    }
                }));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            enabled = false;
            step = Step.IDLE;
        });
    }

    private void tick(Minecraft mc) {
        if (mc.player == null || mc.gameMode == null) return;

        while (key.consumeClick()) {
            enabled = !enabled;
            step = Step.IDLE;
            nextRun = System.currentTimeMillis(); // pierwszy raz od razu
            say(mc, enabled ? "włączony" : "wyłączony");
        }
        if (!enabled) return;

        long now = System.currentTimeMillis();
        if (step == Step.IDLE) {
            // nie przerywaj, gdy masz otwarte jakieś okno
            if (now >= nextRun && mc.screen == null) {
                nextRun = now + INTERVAL_MS;
                mc.player.connection.sendCommand("kit");
                next(Step.KITS);
            }
            return;
        }
        if (now > deadline) {
            say(mc, "nie udało się (etap " + step + "), spróbuję za 5 minut");
            step = Step.IDLE;
            return;
        }
        if (delay > 0) {
            delay--;
            return;
        }
        if (!(mc.screen instanceof AbstractContainerScreen<?> screen)) return;

        AbstractContainerMenu menu = screen.getMenu();
        int size = menu.slots.size() - 36; // bez ekwipunku gracza
        String title = screen.getTitle().getString();

        switch (step) {
            case KITS -> {
                if (title.contains("Zestawy") && size > BEDROCK_SLOT
                        && menu.getSlot(BEDROCK_SLOT).getItem().is(Items.BEDROCK)) {
                    click(mc, menu, BEDROCK_SLOT, ClickType.PICKUP);
                    next(Step.PREVIEW);
                }
            }
            case PREVIEW -> {
                if (!title.contains("Startowy")) return;
                int button = findClaimButton(menu, size);
                if (button >= 0) {
                    click(mc, menu, button, ClickType.PICKUP);
                    next(Step.TAKE_CUBE);
                }
            }
            case TAKE_CUBE -> {
                // okno po odebraniu ma 4 rzędy (36 slotów)
                if (size == 36 && !menu.getSlot(CUBE_SLOT).getItem().isEmpty()) {
                    click(mc, menu, CUBE_SLOT, ClickType.QUICK_MOVE);
                    next(Step.TAKE_CHEQUE);
                }
            }
            case TAKE_CHEQUE -> {
                // czek szukamy po przedmiocie, bo serwer może przesuwać sloty
                int cheque = findCheque(menu, size);
                if (cheque >= 0) {
                    click(mc, menu, cheque, ClickType.QUICK_MOVE);
                    next(Step.CLOSE);
                }
            }
            case CLOSE -> {
                mc.player.closeContainer(); // to samo co Escape
                step = Step.IDLE;
            }
            default -> { }
        }
    }

    private int findCheque(AbstractContainerMenu menu, int size) {
        if (size != 36) return -1;
        for (int i = 0; i < size; i++) {
            if (menu.getSlot(i).getItem().is(Items.PAPER)) return i;
        }
        for (int i = 0; i < size; i++) {
            if (menu.getSlot(i).getItem().getHoverName().getString().toLowerCase().contains("czek")) return i;
        }
        return -1;
    }

    private int findClaimButton(AbstractContainerMenu menu, int size) {
        if (size != 45) return -1;
        for (int i = 36; i < size; i++) {
            ItemStack stack = menu.getSlot(i).getItem();
            if (stack.getHoverName().getString().toLowerCase().contains("odbierz")) return i;
        }
        for (int i = 36; i < size; i++) {
            if (menu.getSlot(i).getItem().is(Items.LIME_DYE)) return i;
        }
        return -1;
    }

    private void click(Minecraft mc, AbstractContainerMenu menu, int slot, ClickType type) {
        mc.gameMode.handleInventoryMouseClick(menu.containerId, slot, 0, type, mc.player);
    }

    private void next(Step newStep) {
        step = newStep;
        delay = DELAY_TICKS;
        deadline = System.currentTimeMillis() + TIMEOUT_MS;
    }

    private void say(Minecraft mc, String text) {
        mc.player.displayClientMessage(Component.literal("[AutoKit] " + text), false);
    }
}
