package com.sysadmindoc.callshield.service

import android.app.admin.DeviceAdminReceiver
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import com.sysadmindoc.callshield.R

/**
 * Caregiver's "Keep CallShield on the phone". A device admin that asks for no
 * policies at all (res/xml/device_admin.xml): while it's active, Android greys
 * out Force stop and sends Uninstall to its own page for turning the admin off
 * first, which shows [onDisableRequested]'s warning. It can't stop that page,
 * only a device owner could, so the switch adds a step and a warning for
 * someone being talked through removing CallShield on a call.
 */
class CallShieldDeviceAdmin : DeviceAdminReceiver() {
    override fun onDisableRequested(
        context: Context,
        intent: Intent,
    ): CharSequence = context.getString(R.string.device_admin_disable_warning)

    companion object {
        fun component(context: Context): ComponentName = ComponentName(context, CallShieldDeviceAdmin::class.java)

        fun isActive(context: Context): Boolean = policies(context)?.isAdminActive(component(context)) == true

        /** Android's own screen for turning the admin on, which the user confirms. */
        fun requestIntent(context: Context): Intent =
            Intent(DevicePolicyManager.ACTION_ADD_DEVICE_ADMIN)
                .putExtra(DevicePolicyManager.EXTRA_DEVICE_ADMIN, component(context))
                .putExtra(DevicePolicyManager.EXTRA_ADD_EXPLANATION, context.getString(R.string.device_admin_explanation))

        fun turnOff(context: Context) {
            policies(context)?.removeActiveAdmin(component(context))
        }

        private fun policies(context: Context): DevicePolicyManager? = context.getSystemService(DevicePolicyManager::class.java)
    }
}
