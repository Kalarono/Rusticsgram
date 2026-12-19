package io.rustics.gram;

import org.unifiedpush.android.embedded_fcm_distributor.DefaultGateway;
import org.unifiedpush.android.embedded_fcm_distributor.EmbeddedDistributorReceiver;
import org.unifiedpush.android.embedded_fcm_distributor.Gateway;

public final class EmbeddedDistributor extends EmbeddedDistributorReceiver {
    @Override
    public Gateway getGateway() {
        return DefaultGateway.INSTANCE;
    }
}
