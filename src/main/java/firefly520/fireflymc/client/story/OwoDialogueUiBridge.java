package firefly520.fireflymc.client.story;

import firefly520.fireflymc.FireflyMCMod;
import firefly520.fireflymc.story.chapter1.network.Chapter1DialogueOpenPayload;
import java.lang.reflect.Method;
import java.util.Optional;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import net.minecraft.ChatFormatting;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/**
 * Runtime reflection bridge to owo-lib 0.12.15.6 ({@code OwoUIAdapter}, {@code Containers},
 * {@code Components.label}, {@code Components.button}) so FireflyMC renders Chapter 1's option
 * dialogue with native owo-ui widgets whenever owo-lib is installed, without adding a compile-time
 * mod dependency to {@code build.gradle}.
 */
public final class OwoDialogueUiBridge {
    private static final String ADAPTER_CLASS = "io.wispforest.owo.ui.core.OwoUIAdapter";
    private static final String CONTAINERS_CLASS = "io.wispforest.owo.ui.container.Containers";
    private static final String COMPONENTS_CLASS = "io.wispforest.owo.ui.component.Components";
    private static final String SIZING_CLASS = "io.wispforest.owo.ui.core.Sizing";
    private static final String SURFACE_CLASS = "io.wispforest.owo.ui.core.Surface";
    private static final String INSETS_CLASS = "io.wispforest.owo.ui.core.Insets";
    private static final String H_ALIGN_CLASS = "io.wispforest.owo.ui.core.HorizontalAlignment";
    private static final String V_ALIGN_CLASS = "io.wispforest.owo.ui.core.VerticalAlignment";
    private static final String OWO_COMPONENT_CLASS = "io.wispforest.owo.ui.core.Component";

    private OwoDialogueUiBridge() {}

    public static boolean isOwoAvailable() {
        try {
            Class.forName(ADAPTER_CLASS, false, OwoDialogueUiBridge.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException ignored) {
            return false;
        }
    }

    /** Mounted handle wrapping an {@code OwoUIAdapter} instance. */
    public static final class Handle {
        private final Object adapter;
        private final Method renderMethod;
        private final Method mouseClickedMethod;
        private final Method mouseReleasedMethod;
        private final Method mouseScrolledMethod;
        private final Method keyPressedMethod;
        private final Method disposeMethod;

        private Handle(Object adapter) throws ReflectiveOperationException {
            this.adapter = adapter;
            Class<?> cls = adapter.getClass();
            this.renderMethod = cls.getMethod("render", GuiGraphics.class, int.class, int.class, float.class);
            this.mouseClickedMethod = cls.getMethod("mouseClicked", double.class, double.class, int.class);
            this.mouseReleasedMethod = cls.getMethod("mouseReleased", double.class, double.class, int.class);
            this.mouseScrolledMethod = cls.getMethod("mouseScrolled", double.class, double.class, double.class, double.class);
            this.keyPressedMethod = cls.getMethod("keyPressed", int.class, int.class, int.class);
            this.disposeMethod = cls.getMethod("dispose");
        }

        public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
            try {
                renderMethod.invoke(adapter, graphics, mouseX, mouseY, partialTick);
            } catch (ReflectiveOperationException ignored) {}
        }

        public boolean mouseClicked(double mouseX, double mouseY, int button) {
            try {
                return (boolean) mouseClickedMethod.invoke(adapter, mouseX, mouseY, button);
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }

        public boolean mouseReleased(double mouseX, double mouseY, int button) {
            try {
                return (boolean) mouseReleasedMethod.invoke(adapter, mouseX, mouseY, button);
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }

        public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
            try {
                return (boolean) mouseScrolledMethod.invoke(adapter, mouseX, mouseY, scrollX, scrollY);
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }

        public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
            try {
                return (boolean) keyPressedMethod.invoke(adapter, keyCode, scanCode, modifiers);
            } catch (ReflectiveOperationException ignored) {
                return false;
            }
        }

        public void dispose() {
            try {
                disposeMethod.invoke(adapter);
            } catch (ReflectiveOperationException ignored) {}
        }
    }

    /**
     * Attempts to mount an owo-ui dialogue card onto {@code screen}. Returns {@link Optional#empty()}
     * if owo-lib is not installed or if reflection setup fails (caller then uses vanilla fallback).
     */
    public static Optional<Handle> tryMount(
        Screen screen,
        Chapter1DialogueOpenPayload payload,
        int screenWidth,
        Consumer<String> onOptionSelected
    ) {
        if (!isOwoAvailable()) {
            return Optional.empty();
        }
        try {
            Class<?> adapterCls = Class.forName(ADAPTER_CLASS);
            Class<?> containersCls = Class.forName(CONTAINERS_CLASS);
            Class<?> componentsCls = Class.forName(COMPONENTS_CLASS);
            Class<?> sizingCls = Class.forName(SIZING_CLASS);
            Class<?> surfaceCls = Class.forName(SURFACE_CLASS);
            Class<?> insetsCls = Class.forName(INSETS_CLASS);
            Class<?> hAlignCls = Class.forName(H_ALIGN_CLASS);
            Class<?> vAlignCls = Class.forName(V_ALIGN_CLASS);
            Class<?> owoCompCls = Class.forName(OWO_COMPONENT_CLASS);

            Method verticalFlow = containersCls.getMethod("verticalFlow", sizingCls, sizingCls);
            BiFunction<Object, Object, Object> rootFactory = (hSize, vSize) -> {
                try {
                    return verticalFlow.invoke(null, hSize, vSize);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            };

            Object adapter = adapterCls
                .getMethod("create", Screen.class, BiFunction.class)
                .invoke(null, screen, rootFactory);
            Object root = adapterCls.getField("rootComponent").get(adapter);

            Object surfaceTranslucent = surfaceCls.getField("VANILLA_TRANSLUCENT").get(null);
            Object surfaceDarkPanel = surfaceCls.getField("DARK_PANEL").get(null);
            Object hCenter = Enum.valueOf(asEnum(hAlignCls), "CENTER");
            Object vCenter = Enum.valueOf(asEnum(vAlignCls), "CENTER");
            Object hLeft = Enum.valueOf(asEnum(hAlignCls), "LEFT");

            invoke(root, "surface", new Class<?>[]{surfaceCls}, surfaceTranslucent);
            invoke(root, "horizontalAlignment", new Class<?>[]{hAlignCls}, hCenter);
            invoke(root, "verticalAlignment", new Class<?>[]{vAlignCls}, vCenter);

            int panelWidth = Math.clamp(screenWidth - 48, 260, 360);
            Object fixedWidth = sizingCls.getMethod("fixed", int.class).invoke(null, panelWidth);
            Object contentSize = sizingCls.getMethod("content").invoke(null);
            Object panel = verticalFlow.invoke(null, fixedWidth, contentSize);
            Object pad14 = insetsCls.getMethod("of", int.class).invoke(null, 14);
            invoke(panel, "surface", new Class<?>[]{surfaceCls}, surfaceDarkPanel);
            invoke(panel, "padding", new Class<?>[]{insetsCls}, pad14);
            invoke(panel, "horizontalAlignment", new Class<?>[]{hAlignCls}, hLeft);
            invoke(panel, "gap", new Class<?>[]{int.class}, 6);

            Method labelMethod = componentsCls.getMethod("label", Component.class);
            Method buttonMethod = componentsCls.getMethod("button", Component.class, Consumer.class);

            // Speaker header
            Component header = payload.speakerName().copy().withStyle(ChatFormatting.AQUA, ChatFormatting.BOLD);
            Object speakerLabel = labelMethod.invoke(null, header);
            invoke(speakerLabel, "maxWidth", new Class<?>[]{int.class}, panelWidth - 28);
            invoke(panel, "child", new Class<?>[]{owoCompCls}, speakerLabel);

            // Dialogue lines
            for (Component line : payload.lines()) {
                Object lineLabel = labelMethod.invoke(null, line);
                invoke(lineLabel, "maxWidth", new Class<?>[]{int.class}, panelWidth - 28);
                invoke(panel, "child", new Class<?>[]{owoCompCls}, lineLabel);
            }

            // Option buttons (owo ButtonComponent)
            Object btnWidth = sizingCls.getMethod("fixed", int.class).invoke(null, panelWidth - 28);
            Object btnHeight = sizingCls.getMethod("fixed", int.class).invoke(null, 20);
            for (Chapter1DialogueOpenPayload.OptionEntry option : payload.options()) {
                Component label = option.visited()
                    ? option.label().copy().withStyle(ChatFormatting.GRAY)
                    : option.label();
                Consumer<Object> clickHandler = btn -> onOptionSelected.accept(option.optionId());
                Object button = buttonMethod.invoke(null, label, clickHandler);
                invoke(button, "horizontalSizing", new Class<?>[]{sizingCls}, btnWidth);
                invoke(button, "verticalSizing", new Class<?>[]{sizingCls}, btnHeight);
                invoke(panel, "child", new Class<?>[]{owoCompCls}, button);
            }

            invoke(root, "child", new Class<?>[]{owoCompCls}, panel);
            adapterCls.getMethod("inflateAndMount").invoke(adapter);
            return Optional.of(new Handle(adapter));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            FireflyMCMod.LOGGER.warn(
                "[Chapter1] owo-ui mount failed, falling back to vanilla screen: {}",
                exception.getMessage()
            );
            return Optional.empty();
        }
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static Class<Enum> asEnum(Class<?> cls) {
        return (Class<Enum>) cls;
    }

    private static Object invoke(Object target, String name, Class<?>[] types, Object... args)
        throws ReflectiveOperationException {
        Method method = target.getClass().getMethod(name, types);
        return method.invoke(target, args);
    }
}
