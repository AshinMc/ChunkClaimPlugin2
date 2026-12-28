package org.ashin.chunkClaimPlugin2.input;

import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Pure-reflection adapter for Paper 1.21.6+ native Minecraft Dialog UI.
 * Requires zero compile-time Paper dependency and safely falls back to chat prompts
 * on Spigot, older Paper builds (1.19.4–1.21.5), or any incompatible API revision.
 */
public final class PaperDialogInputService {

    private static final boolean SUPPORTED;
    private static final Class<?> DIALOG_CLASS;
    private static final Method SHOW_DIALOG_METHOD;
    private static final AtomicBoolean WARNED_FAILURE = new AtomicBoolean(false);

    static {
        Class<?> dialogCls = null;
        Method showMethod = null;
        boolean ok = false;
        try {
            dialogCls = Class.forName("io.papermc.paper.dialog.Dialog");
            showMethod = Player.class.getMethod("showDialog", dialogCls);
            Class.forName("io.papermc.paper.registry.data.dialog.DialogBase");
            Class.forName("io.papermc.paper.registry.data.dialog.input.DialogInput");
            Class.forName("io.papermc.paper.registry.data.dialog.type.DialogType");
            Class.forName("io.papermc.paper.registry.data.dialog.ActionButton");
            Class.forName("io.papermc.paper.registry.data.dialog.action.DialogAction");
            Class.forName("io.papermc.paper.registry.data.dialog.action.DialogActionCallback");
            Class.forName("io.papermc.paper.registry.data.dialog.body.DialogBody");
            Class.forName("net.kyori.adventure.text.Component");
            ok = true;
        } catch (Throwable ignored) {
        }
        DIALOG_CLASS = dialogCls;
        SHOW_DIALOG_METHOD = showMethod;
        SUPPORTED = ok;
    }

    private PaperDialogInputService() {}

    public static boolean isSupported() {
        return SUPPORTED;
    }

    /**
     * Attempts to display a native Paper 1.21.6+ confirmation dialog with a single text input.
     *
     * @return true if the dialog was opened, false if unsupported or failed (caller should fall back to chat).
     */
    public static boolean openTextDialog(JavaPlugin plugin, Player player,
                                         String title, String body,
                                         String inputLabel, String initialValue, int maxLength,
                                         String confirmLabel, String cancelLabel,
                                         Consumer<String> onSubmit) {
        if (!SUPPORTED || player == null || onSubmit == null) {
            return false;
        }
        try {
            Class<?> componentClass = Class.forName("net.kyori.adventure.text.Component");
            Method textMethod = componentClass.getMethod("text", String.class);

            Object titleComp = textMethod.invoke(null, title != null ? title : "");
            Object bodyComp = textMethod.invoke(null, body != null ? body : "");
            Object labelComp = textMethod.invoke(null, inputLabel != null ? inputLabel : "");
            Object confirmComp = textMethod.invoke(null, confirmLabel != null ? confirmLabel : "Confirm");
            Object cancelComp = textMethod.invoke(null, cancelLabel != null ? cancelLabel : "Cancel");
            Object emptyComp = textMethod.invoke(null, "");

            // Build DialogBody.plainMessage(bodyComp)
            Class<?> dialogBodyClass = Class.forName("io.papermc.paper.registry.data.dialog.body.DialogBody");
            Method plainMessage = findMethod(dialogBodyClass, "plainMessage", 1);
            Object bodyObj = plainMessage.invoke(null, bodyComp);

            // Build DialogInput.text("value", labelComp).initial(...).maxLength(...).build()
            Class<?> dialogInputClass = Class.forName("io.papermc.paper.registry.data.dialog.input.DialogInput");
            Method textInputMethod = dialogInputClass.getMethod("text", String.class, componentClass);
            Object inputBuilder = textInputMethod.invoke(null, "value", labelComp);
            if (initialValue != null && !initialValue.isEmpty()) {
                Method initialMethod = findMethod(inputBuilder.getClass(), "initial", 1);
                if (initialMethod != null) {
                    inputBuilder = initialMethod.invoke(inputBuilder, initialValue);
                }
            }
            if (maxLength > 0) {
                Method maxLenMethod = findMethod(inputBuilder.getClass(), "maxLength", 1);
                if (maxLenMethod != null) {
                    inputBuilder = maxLenMethod.invoke(inputBuilder, maxLength);
                }
            }
            Object inputObj = inputBuilder.getClass().getMethod("build").invoke(inputBuilder);

            // Build DialogBase
            Class<?> dialogBaseClass = Class.forName("io.papermc.paper.registry.data.dialog.DialogBase");
            Method baseBuilderMethod = dialogBaseClass.getMethod("builder", componentClass);
            Object baseBuilder = baseBuilderMethod.invoke(null, titleComp);
            baseBuilder = findMethod(baseBuilder.getClass(), "body", 1).invoke(baseBuilder, List.of(bodyObj));
            baseBuilder = findMethod(baseBuilder.getClass(), "inputs", 1).invoke(baseBuilder, List.of(inputObj));
            Method canCloseMethod = findMethod(baseBuilder.getClass(), "canCloseWithEscape", 1);
            if (canCloseMethod != null) {
                baseBuilder = canCloseMethod.invoke(baseBuilder, true);
            }
            Object dialogBase = baseBuilder.getClass().getMethod("build").invoke(baseBuilder);

            // Build DialogAction.customClick(callback, ClickCallback.Options.builder().uses(1).build())
            Class<?> callbackClass = Class.forName("io.papermc.paper.registry.data.dialog.action.DialogActionCallback");
            Object callbackProxy = Proxy.newProxyInstance(
                    callbackClass.getClassLoader(),
                    new Class<?>[]{callbackClass},
                    (proxy, method, args) -> {
                        if ("accept".equals(method.getName()) && args != null && args.length >= 1 && args[0] != null) {
                            Method getText = args[0].getClass().getMethod("getText", String.class);
                            Object raw = getText.invoke(args[0], "value");
                            String value = raw != null ? raw.toString().trim() : "";
                            plugin.getServer().getScheduler().runTask(plugin, () -> {
                                if (player.isOnline()) {
                                    onSubmit.accept(value);
                                }
                            });
                        }
                        return null;
                    }
            );

            Class<?> optionsClass = Class.forName("net.kyori.adventure.text.event.ClickCallback$Options");
            Object optionsBuilder = optionsClass.getMethod("builder").invoke(null);
            optionsBuilder = optionsBuilder.getClass().getMethod("uses", int.class).invoke(optionsBuilder, 1);
            Object options = optionsBuilder.getClass().getMethod("build").invoke(optionsBuilder);

            Class<?> dialogActionClass = Class.forName("io.papermc.paper.registry.data.dialog.action.DialogAction");
            Method customClick = findMethod(dialogActionClass, "customClick", 2);
            Object confirmAction = customClick.invoke(null, callbackProxy, options);

            // Build confirmation buttons
            Class<?> actionButtonClass = Class.forName("io.papermc.paper.registry.data.dialog.ActionButton");
            Method createButton = actionButtonClass.getMethod("create", componentClass, componentClass, int.class, dialogActionClass);
            Object yesButton = createButton.invoke(null, confirmComp, emptyComp, 150, confirmAction);
            Object noButton = createButton.invoke(null, cancelComp, emptyComp, 150, null);

            // Build DialogType.confirmation(yesButton, noButton)
            Class<?> dialogTypeClass = Class.forName("io.papermc.paper.registry.data.dialog.type.DialogType");
            Method confirmationMethod = findMethod(dialogTypeClass, "confirmation", 2);
            Object dialogType = confirmationMethod.invoke(null, yesButton, noButton);

            // Dialog.create(factory -> factory.empty().base(dialogBase).type(dialogType))
            Consumer<Object> configurer = factory -> {
                try {
                    Object entryBuilder = factory.getClass().getMethod("empty").invoke(factory);
                    entryBuilder = findMethod(entryBuilder.getClass(), "base", 1).invoke(entryBuilder, dialogBase);
                    findMethod(entryBuilder.getClass(), "type", 1).invoke(entryBuilder, dialogType);
                } catch (Throwable t) {
                    throw new RuntimeException(t);
                }
            };
            Method createDialog = findMethod(DIALOG_CLASS, "create", 1);
            Object dialog = createDialog.invoke(null, configurer);

            SHOW_DIALOG_METHOD.invoke(player, dialog);
            return true;
        } catch (Throwable t) {
            if (WARNED_FAILURE.compareAndSet(false, true)) {
                plugin.getLogger().warning("Paper Dialog UI unavailable or incompatible (" + t.getMessage() + "); falling back to chat prompts.");
            }
            return false;
        }
    }

    private static Method findMethod(Class<?> cls, String name, int paramCount) {
        for (Method m : cls.getMethods()) {
            if (m.getName().equals(name) && m.getParameterCount() == paramCount) {
                return m;
            }
        }
        return null;
    }
}
