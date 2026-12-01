package com.kawana87.ironlog

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import androidx.activity.result.ActivityResult
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.health.connect.client.permission.HealthPermission
import androidx.health.connect.client.records.WeightRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import com.getcapacitor.JSArray
import com.getcapacitor.JSObject
import com.getcapacitor.Plugin
import com.getcapacitor.PluginCall
import com.getcapacitor.PluginMethod
import com.getcapacitor.annotation.ActivityCallback
import com.getcapacitor.annotation.CapacitorPlugin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.time.Instant

/**
 * Reads weigh-ins (e.g. from a VeSync / Etekcity scale) out of Android Health Connect.
 * Read-only: Iron Log never writes to Health Connect.
 */
@CapacitorPlugin(name = "HealthWeight")
class HealthWeightPlugin : Plugin() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val perms = setOf(HealthPermission.getReadPermission(WeightRecord::class))
    private val hcPackage = "com.google.android.apps.healthdata"

    private fun sdkStatus(): Int = HealthConnectClient.getSdkStatus(context, hcPackage)

    @PluginMethod
    fun status(call: PluginCall) {
        val st = sdkStatus()
        val ret = JSObject()
        ret.put("available", st == HealthConnectClient.SDK_AVAILABLE)
        ret.put("needsUpdate", st == HealthConnectClient.SDK_UNAVAILABLE_PROVIDER_UPDATE_REQUIRED)
        if (st != HealthConnectClient.SDK_AVAILABLE) {
            ret.put("granted", false)
            call.resolve(ret)
            return
        }
        scope.launch {
            try {
                val granted = HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
                ret.put("granted", granted.containsAll(perms))
                call.resolve(ret)
            } catch (e: Exception) {
                call.reject(e.message ?: "Couldn't check Health Connect permission")
            }
        }
    }

    @PluginMethod
    fun requestPermission(call: PluginCall) {
        if (sdkStatus() != HealthConnectClient.SDK_AVAILABLE) {
            call.reject("Health Connect isn't available")
            return
        }
        try {
            val intent = PermissionController.createRequestPermissionResultContract().createIntent(context, perms)
            startActivityForResult(call, intent, "onPermissionResult")
        } catch (e: Exception) {
            call.reject(e.message ?: "Couldn't open the Health Connect permission screen")
        }
    }

    @ActivityCallback
    private fun onPermissionResult(call: PluginCall?, result: ActivityResult) {
        if (call == null) return
        // The result can be incomplete on some phones, so ask Health Connect directly.
        scope.launch {
            val ret = JSObject()
            try {
                val granted = HealthConnectClient.getOrCreate(context).permissionController.getGrantedPermissions()
                ret.put("granted", granted.containsAll(perms))
            } catch (e: Exception) {
                val parsed = PermissionController.createRequestPermissionResultContract().parseResult(result.resultCode, result.data)
                ret.put("granted", parsed.containsAll(perms))
            }
            call.resolve(ret)
        }
    }

    @PluginMethod
    fun readWeights(call: PluginCall) {
        val since = call.getLong("since") ?: 0L
        scope.launch {
            try {
                val client = HealthConnectClient.getOrCreate(context)
                val out = JSArray()
                var token: String? = null
                var pages = 0
                do {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            recordType = WeightRecord::class,
                            timeRangeFilter = TimeRangeFilter.after(Instant.ofEpochMilli(since)),
                            pageSize = 1000,
                            pageToken = token
                        )
                    )
                    for (r in resp.records) {
                        val o = JSObject()
                        o.put("id", r.metadata.id)
                        o.put("ts", r.time.toEpochMilli())
                        o.put("kg", r.weight.inKilograms)
                        o.put("src", r.metadata.dataOrigin.packageName)
                        out.put(o)
                    }
                    token = resp.pageToken
                    pages++
                } while (token != null && pages < 20)
                val ret = JSObject()
                ret.put("records", out)
                call.resolve(ret)
            } catch (e: SecurityException) {
                call.reject("Iron Log doesn't have permission to read weight")
            } catch (e: Exception) {
                call.reject(e.message ?: "Couldn't read from Health Connect")
            }
        }
    }

    @PluginMethod
    fun openSettings(call: PluginCall) {
        try {
            val i = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            call.resolve()
        } catch (e: ActivityNotFoundException) {
            call.reject("Couldn't open Health Connect")
        }
    }

    @PluginMethod
    fun openStore(call: PluginCall) {
        try {
            val i = Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$hcPackage&url=healthconnect%3A%2F%2Fonboarding"))
            i.setPackage("com.android.vending")
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(i)
            call.resolve()
        } catch (e: ActivityNotFoundException) {
            call.reject("Couldn't open the Play Store")
        }
    }
}
