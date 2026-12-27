/*
 * Adapted from Morphe Patches shared/misc/gms/MicroGSupportPatch.kt:
 * https://github.com/MorpheApp/morphe-patches
 */

package app.morphe.patches.splitwise.misc.gms

import app.morphe.patcher.StringComparisonType
import app.morphe.patcher.extensions.InstructionExtensions.addInstruction
import app.morphe.patcher.patch.InstallerType
import app.morphe.patcher.patch.Patch
import app.morphe.patcher.patch.PatchAvailability
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.replaceStrings
import app.morphe.patcher.patch.resourceXml
import app.morphe.patcher.patch.stringOption
import app.morphe.patcher.string
import app.morphe.patcher.util.returnEarly
import app.morphe.patches.all.misc.gms.gmsCorePackageQueriesPatch
import app.morphe.patches.shared.Constants as AppConstants
import app.morphe.patches.shared.misc.gms.CredentialProviderFrameworkImplFingerprint
import app.morphe.patches.shared.misc.gms.GMS_CORE_EXTENSION_CLASS
import app.morphe.patches.shared.misc.gms.GmsConstants
import app.morphe.patches.shared.misc.gms.GmsCoreSupportVendorFingerprint
import app.morphe.patches.shared.misc.gms.GooglePlayUtilityFingerprint
import app.morphe.patches.shared.misc.gms.ServiceCheckFingerprint
import app.morphe.patches.splitwise.misc.gms.Constants.GMS_CORE_VENDOR_GROUP_ID
import app.morphe.patches.splitwise.misc.gms.Constants.MORPHE_SPLITWISE_PACKAGE_NAME
import app.morphe.patches.splitwise.misc.gms.Constants.SPLITWISE_PACKAGE_NAME
import app.morphe.patches.splitwise.misc.gms.Constants.SPLITWISE_PACKAGE_SIGNATURE
import com.android.tools.smali.dexlib2.util.MethodUtil
import java.util.logging.Logger

private val logger = Logger.getLogger(Patch::class.java.name)

private val VALID_PACKAGE_NAME_REGEX = Regex("^[a-zA-Z][a-zA-Z0-9_]*(\\.[a-zA-Z][a-zA-Z0-9_]*)+$")

private const val DEFAULT_SPLASH_ACTIVITY =
    "com.Splitwise.SplitwiseMobile.views.SplitwiseSplashScreen"

private var launcherActivityClassName: String? = null

@Suppress("unused")
val gmsCoreSupportPatch = patch(
    name = "GmsCore support",
    description = "Allows Splitwise to work without root and use Google login by using a different " +
        "package name with GmsCore (MicroG) instead of Google Play Services.",
    default = true,
) {
    compatibleWith(AppConstants.SPLITWISE)

    availability { installer, _ ->
        when (installer) {
            InstallerType.MOUNT -> PatchAvailability.UNAVAILABLE
            InstallerType.STANDARD, InstallerType.SHIZUKU -> PatchAvailability.ENABLED
        }
    }

    val packageNameOption = stringOption(
        key = "packageName",
        default = MORPHE_SPLITWISE_PACKAGE_NAME,
        values = mapOf(
            "Default" to MORPHE_SPLITWISE_PACKAGE_NAME,
            "Original" to SPLITWISE_PACKAGE_NAME,
        ),
        title = "Package name",
        description = "Package name for the patched Splitwise app. " +
            "Morphe MicroG requires names starting with \"$GMS_CORE_VENDOR_GROUP_ID.\" " +
            "unless keeping the original package name.",
        required = true,
    ) { value ->
        value != null && value.matches(VALID_PACKAGE_NAME_REGEX)
    }

    dependsOn(gmsCorePackageQueriesPatch)

    extendWith("extensions/extension.mpe")

    execute {
        val fromPackageName = SPLITWISE_PACKAGE_NAME
        val toPackageName = packageNameOption.value!!
        val gmsCorePackageName = "$GMS_CORE_VENDOR_GROUP_ID.android.gms"

        // 1. Patch AndroidManifest.xml (package name, authorities, permissions, spoofing metadata, queries).
        resourceXml("AndroidManifest.xml").use { manifest ->
            fun resolveName(rawName: String?): String? {
                if (rawName.isNullOrBlank()) return null
                return when {
                    rawName.startsWith('.') -> fromPackageName + rawName
                    !rawName.contains('.') -> "$fromPackageName.$rawName"
                    else -> rawName
                }
            }

            launcherActivityClassName =
                manifest.elements("activity").firstOrNull { element ->
                    element.elements("intent-filter").any { filter ->
                        filter.elements("action").any {
                            it.attribute("android:name") == "android.intent.action.MAIN"
                        } && filter.elements("category").any {
                            it.attribute("android:name") == "android.intent.category.LAUNCHER"
                        }
                    }
                }?.let {
                    resolveName(it.attribute("android:name"))
                } ?: manifest.elements("activity-alias").firstOrNull { element ->
                    element.elements("intent-filter").any { filter ->
                        filter.elements("action").any {
                            it.attribute("android:name") == "android.intent.action.MAIN"
                        } && filter.elements("category").any {
                            it.attribute("android:name") == "android.intent.category.LAUNCHER"
                        }
                    }
                }?.let {
                    resolveName(it.attribute("android:targetActivity"))
                }

            val transformations = mapOf(
                "$fromPackageName.permission.C2D_MESSAGE" to "$toPackageName.permission.C2D_MESSAGE",
                "$fromPackageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" to
                    "$toPackageName.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION",
                "com.google.android.c2dm" to "$GMS_CORE_VENDOR_GROUP_ID.android.c2dm",
                "com.google.android.libraries.photos.api.mars" to
                    "$GMS_CORE_VENDOR_GROUP_ID.android.apps.photos.api.mars",
            )

            // Replace package name, provider authorities, and GMS permission/provider names.
            manifest.elements().forEach { element ->
                element.attributeNames.forEach attributes@{ attrName ->
                    val value = element.attribute(attrName) ?: return@attributes
                    var replaced = if (
                        (attrName == "package" || attrName == "android:authorities") &&
                        value.startsWith(fromPackageName)
                    ) {
                        toPackageName + value.removePrefix(fromPackageName)
                    } else {
                        value
                    }
                    transformations.forEach { (from, to) -> replaced = replaced.replace(from, to) }
                    if (replaced != value) element.setAttribute(attrName, replaced)
                }
            }

            // Ensure GmsCore spoofing metadata is declared on <application>.
            val application = manifest.elements("application").first()
            application.appendChild("meta-data") {
                setAttribute("android:name", "$GMS_CORE_VENDOR_GROUP_ID.android.gms.SPOOFED_PACKAGE_NAME")
                setAttribute("android:value", fromPackageName)
            }
            application.appendChild("meta-data") {
                setAttribute(
                    "android:name",
                    "$GMS_CORE_VENDOR_GROUP_ID.android.gms.SPOOFED_PACKAGE_SIGNATURE",
                )
                setAttribute("android:value", SPLITWISE_PACKAGE_SIGNATURE)
            }

            // Make Morphe MicroG visible on Android 11+.
            val existingQueries = manifest.elements("queries").firstOrNull()
            if (existingQueries != null) {
                val hasGmsQuery = existingQueries.elements("package").any {
                    it.attribute("android:name") == gmsCorePackageName
                }
                if (!hasGmsQuery) {
                    existingQueries.appendChild("package") {
                        setAttribute("android:name", gmsCorePackageName)
                    }
                }
            } else {
                manifest.root.appendChild("queries") {
                    appendChild("package") {
                        setAttribute("android:name", gmsCorePackageName)
                    }
                }
            }
        }

        // 2. Bypass Google Play Services availability checks BEFORE replaceStrings rewrites
        //    "com.google.android.gms" (which GooglePlayUtilityFingerprint matches on).
        GooglePlayUtilityFingerprint.matchOrNull()?.method?.let {
            it.returnEarly(0)
            logger.info("GooglePlayUtilityFingerprint matched and bypassed.")
        } ?: logger.warning("GooglePlayUtilityFingerprint did not match; skipping availability override.")

        ServiceCheckFingerprint.matchOrNull()?.method?.let {
            it.returnEarly()
            logger.info("ServiceCheckFingerprint matched and bypassed.")
        } ?: logger.warning("ServiceCheckFingerprint did not match; skipping service check override.")

        // 3. Disable Android 14+ system CredentialManager provider so Credential Manager falls back
        //    to CredentialProviderPlayServicesImpl (which gets routed to GmsCore/MicroG below)
        //    instead of invoking real Google Play Services through the OS framework.
        CredentialProviderFrameworkImplFingerprint.matchOrNull()?.method?.let {
            it.returnEarly(false)
            logger.info("CredentialProviderFrameworkImpl.isAvailableOnDevice bypassed.")
        } ?: logger.warning(
            "CredentialProviderFrameworkImpl did not match; skipping CredentialManager framework override."
        )

        // 4. Rewrite Google Play Services bytecode strings and content:// URIs to GmsCore.
        val exactReplacements = listOf(
            "com.google" to GMS_CORE_VENDOR_GROUP_ID,
            "com.google.android.gms" to gmsCorePackageName,
            "$fromPackageName.SuggestionProvider" to "$toPackageName.SuggestionProvider",
            "$fromPackageName.fileprovider" to "$toPackageName.fileprovider",
        ) + (GmsConstants.PERMISSIONS + GmsConstants.ACTIONS + GmsConstants.AUTHORITIES).map { entry ->
            entry to entry.replace("com.google", GMS_CORE_VENDOR_GROUP_ID)
        }

        replaceStrings(exactReplacements.map { (from, to) -> string(from) to to })

        val authorityUriPrefixes = GmsConstants.AUTHORITIES.map { it to "content://$it" }
        replaceStrings(string("content://", StringComparisonType.STARTS_WITH)) { _, _, value ->
            for ((_, uriPrefix) in authorityUriPrefixes) {
                if (value.startsWith(uriPrefix)) {
                    return@replaceStrings value.replace(
                        uriPrefix,
                        uriPrefix.replace("com.google", GMS_CORE_VENDOR_GROUP_ID),
                    )
                }
            }
            null
        }

        // 5. Configure the vendor group ID inside the injected extension.
        GmsCoreSupportVendorFingerprint.method.returnEarly(GMS_CORE_VENDOR_GROUP_ID)

        // 6. Hook the launcher activity's onCreate(Bundle) to verify MicroG at startup.
        val targetActivity = launcherActivityClassName ?: DEFAULT_SPLASH_ACTIVITY
        var hooked = false
        var type: String? = "L${targetActivity.replace('.', '/')};"
        while (type != null) {
            if (
                type.startsWith("Landroid/") ||
                type.startsWith("Landroidx/") ||
                type.startsWith("Ljava/") ||
                type.startsWith("Lkotlin/")
            ) {
                break
            }

            val classDef = classDefByOrNull(type) ?: break
            val onCreate = classDef.methods.firstOrNull {
                it.name == "onCreate" &&
                    it.parameterTypes.size == 1 &&
                    it.parameterTypes[0] == "Landroid/os/Bundle;" &&
                    it.returnType == "V"
            }
            if (onCreate != null) {
                mutableClassDefBy(classDef).methods.first {
                    MethodUtil.methodSignaturesMatch(it, onCreate)
                }.addInstruction(
                    0,
                    "invoke-static { p0 }, $GMS_CORE_EXTENSION_CLASS->" +
                        "checkGmsCore(Landroid/app/Activity;)V",
                )
                hooked = true
                break
            }
            type = classDef.superclass
        }
        if (!hooked) {
            logger.warning(
                "Could not locate onCreate(Bundle) on launcher activity '$targetActivity'; " +
                    "startup MicroG check will be skipped."
            )
        }
    }
}
