package com.svenuks.imsforpixel

import android.os.Build
import android.os.IBinder

object ImsQueryTool {
    private val LEGACY_QUALCOMM_DEVICES = setOf(
        "blueline", "crosshatch", "sargo", "bonito",
        "flame", "coral", "sunfish", "bramble", "redfin", "barbet"
    )
    // TelephonyManager.getBitMaskForNetworkType(NETWORK_TYPE_IWLAN=18) == 1 << 17
    private const val NETWORK_TYPE_IWLAN_BITMASK = 1 shl (18 - 1)

    @JvmStatic
    fun main(args: Array<String>) {
        try {
            val serviceManagerClass = Class.forName("android.os.ServiceManager")
            val getServiceMethod = serviceManagerClass.getMethod("getService", String::class.java)
            
            val isubBinder = getServiceMethod.invoke(null, "isub") as? IBinder ?: return
            val isubStubClass = Class.forName("com.android.internal.telephony.ISub\$Stub")
            val isubAsInterface = isubStubClass.getMethod("asInterface", IBinder::class.java)
            val isubService = isubAsInterface.invoke(null, isubBinder)
            
            val iSubClass = Class.forName("com.android.internal.telephony.ISub")
            
            val phoneBinder = getServiceMethod.invoke(null, "phone") as IBinder
            val stubClass = Class.forName("com.android.internal.telephony.ITelephony\$Stub")
            val asInterfaceMethod = stubClass.getMethod("asInterface", IBinder::class.java)
            val telephonyService = asInterfaceMethod.invoke(null, phoneBinder)
            val iTelephonyClass = Class.forName("com.android.internal.telephony.ITelephony")

            for (slot in 0..1) {
                var subId = -1
                try {
                    val getSubIdMethod = iSubClass.declaredMethods.firstOrNull { 
                        it.name == "getSubId" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
                    }
                    if (getSubIdMethod != null) {
                        getSubIdMethod.isAccessible = true
                        val res = getSubIdMethod.invoke(isubService, slot)
                        subId = when (res) {
                            is IntArray -> if (res.isNotEmpty()) res[0] else -1
                            is Int -> res
                            is Array<*> -> if (res.isNotEmpty()) (res[0] as? Int ?: -1) else -1
                            else -> -1
                        }
                    }
                } catch (e: Exception) {}

                val isImsRegistered = checkImsRegistered(telephonyService, iTelephonyClass, subId, slot)
                println("RESULT:$slot:$isImsRegistered")
                val diag = diagnoseFailureReason(isImsRegistered, subId)
                println("DIAG:$slot:$diag")
                val apnIwlan = checkImsApnIwlanIssue(subId)
                println("APN_IWLAN:$slot:${apnIwlan ?: "OK"}")
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    private fun checkImsApnIwlanIssue(subId: Int): String? {
        if (subId <= 0 || subId == Int.MAX_VALUE) return null
        return try {
            val output = runShellOutput(
                "content", "query",
                "--uri", "content://telephony/carriers/subId/$subId",
                "--projection", "_id,type,network_type_bitmask"
            )
            if (output.isBlank() || output.contains("No result", ignoreCase = true)) return null

            val idRegex = Regex("""(?:^|,\s*)_id=(\d+)""")
            val typeRegex = Regex("""(?:^|,\s*)type=(.*?)(?:,\s*[a-zA-Z_]+=|$)""")
            val maskRegex = Regex("""(?:^|,\s*)network_type_bitmask=(-?\d+)""")

            for (line in output.lines()) {
                if (!line.startsWith("Row:")) continue
                val body = line.substringAfter(" ")
                val typeStr = typeRegex.find(body)?.groupValues?.get(1)?.trim() ?: continue
                val hasIms = typeStr.split(',').any { it.trim().equals("ims", ignoreCase = true) }
                if (!hasIms) continue

                val id = idRegex.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                val bitmask = maskRegex.find(body)?.groupValues?.get(1)?.toIntOrNull() ?: continue
                if (bitmask > 0 && (bitmask and NETWORK_TYPE_IWLAN_BITMASK) == 0) {
                    val newBitmask = bitmask or NETWORK_TYPE_IWLAN_BITMASK
                    return "$id:$newBitmask"
                }
            }
            null
        } catch (_: Exception) {
            null
        }
    }

    private fun diagnoseFailureReason(isImsRegistered: Boolean, subId: Int): String {
        if (isImsRegistered) return "OK"
        if (subId <= 0 || subId == Int.MAX_VALUE) return "NO_SIM"

        val device = Build.DEVICE?.lowercase() ?: ""
        val hardware = Build.HARDWARE?.lowercase() ?: ""
        if (device in LEGACY_QUALCOMM_DEVICES || hardware in LEGACY_QUALCOMM_DEVICES) {
            return "LEGACY_QUALCOMM"
        }

        // Only query shell-accessible settings/provider when unregistered
        try {
            val dataVal = runShellOutput("settings", "get", "global", "mobile_data").trim()
            if (dataVal == "0") return "DATA_OFF"
        } catch (_: Exception) {}

        try {
            val apns = runShellOutput("content", "query", "--uri", "content://telephony/carriers/subId/$subId", "--projection", "type")
            if (apns.isNotBlank() && !apns.contains("No result", ignoreCase = true) && !apns.contains("ims", ignoreCase = true)) {
                return "NO_IMS_APN"
            }
        } catch (_: Exception) {}

        return "OK"
    }

    private fun runShellOutput(vararg cmd: String): String {
        val proc = ProcessBuilder(*cmd).redirectErrorStream(true).start()
        return proc.inputStream.bufferedReader().use { it.readText() }
    }

    private fun checkImsRegistered(telephonyService: Any, iTelephonyClass: Class<*>, subId: Int, slot: Int): Boolean {
        if (subId == -1 || subId == Int.MAX_VALUE) return false
        
        // 1. Try isImsRegisteredForSubscriber(subId)
        try {
            val method = iTelephonyClass.declaredMethods.firstOrNull {
                it.name == "isImsRegisteredForSubscriber" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (method != null) {
                method.isAccessible = true
                val res = method.invoke(telephonyService, subId) as? Boolean
                if (res != null) return res
            }
        } catch (e: Exception) {}

        // 2. Try isImsRegistered(subId)
        try {
            val method = iTelephonyClass.declaredMethods.firstOrNull {
                it.name == "isImsRegistered" && it.parameterTypes.size == 1 && it.parameterTypes[0] == Int::class.javaPrimitiveType
            }
            if (method != null) {
                method.isAccessible = true
                val res = method.invoke(telephonyService, subId) as? Boolean
                if (res != null) return res
            }
        } catch (e: Exception) {}

        // 3. Fallback to isImsRegistered(slot)
        try {
            val method = iTelephonyClass.declaredMethods.firstOrNull {
                it.name == "isImsRegistered"
            }
            if (method != null) {
                method.isAccessible = true
                val res = method.invoke(telephonyService, slot) as? Boolean
                if (res != null) return res
            }
        } catch (e: Exception) {}

        return false
    }
}


