package coint.mixin.appliedenergistics2;

import java.util.HashMap;

import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;

import appeng.api.storage.IMEMonitor;
import appeng.api.storage.IMEMonitorHandlerReceiver;
import appeng.me.cache.NetworkMonitor;
import appeng.me.storage.MEMonitorPassThrough;

/**
 * Interfaces create one pass-through per stack type. An empty pass-through only forwards to an empty map, yet the
 * network retains it and visits it on every pattern rebuild. Only manage the stock AE2 pair, since subclasses can
 * do their own work in postChange. AE2 still disconnects the old monitor and reports inventory changes on a switch.
 */
@Mixin(value = MEMonitorPassThrough.class, remap = false)
public abstract class MixinMonitorPassThroughSubscription {

    @Shadow
    @Final
    private HashMap<IMEMonitorHandlerReceiver, Object> listeners;

    @Shadow
    private IMEMonitor<?> monitor;

    @Unique
    private boolean cointcore$subscribed;

    @Unique
    private boolean cointcore$stockPair() {
        return monitor != null && monitor.getClass() == NetworkMonitor.class
            && ((Object) this).getClass() == MEMonitorPassThrough.class;
    }

    @WrapWithCondition(
        method = "setInternal",
        at = @At(
            value = "INVOKE",
            target = "Lappeng/api/storage/IMEMonitor;addListener(Lappeng/api/storage/IMEMonitorHandlerReceiver;Ljava/lang/Object;)V"),
        require = 1)
    private boolean cointcore$subscribeIfNeeded(IMEMonitor<?> parent, IMEMonitorHandlerReceiver receiver,
        Object token) {
        if (!cointcore$stockPair()) return true;
        // MEPassThrough's constructor calls setInternal before the listener map has been initialized.
        cointcore$subscribed = listeners != null && !listeners.isEmpty();
        return cointcore$subscribed;
    }

    // Both notification methods also remove invalid receivers directly through their iterators.
    @Inject(method = { "addListener", "removeListener", "postChange", "onListUpdate" }, at = @At("RETURN"), require = 4)
    private void cointcore$syncSubscription(CallbackInfo ci) {
        if (!cointcore$stockPair() || listeners == null) return;
        boolean needed = !listeners.isEmpty();
        if (needed == cointcore$subscribed) return;

        cointcore$subscribed = needed;
        IMEMonitorHandlerReceiver self = (IMEMonitorHandlerReceiver) (Object) this;
        if (needed) monitor.addListener(self, monitor);
        else monitor.removeListener(self);
    }
}
