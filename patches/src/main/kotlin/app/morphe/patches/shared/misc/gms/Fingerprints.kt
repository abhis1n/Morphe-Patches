package app.morphe.patches.shared.misc.gms

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.AccessFlags

internal const val GMS_CORE_EXTENSION_CLASS =
    "Lapp/morphe/extension/shared/patches/GmsCoreSupportPatch;"

internal object GooglePlayUtilityFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "I",
    parameters = listOf("L", "I"),
    filters = listOf(
        string("MetadataValueReader"),
        string("This should never happen."),
        string("com.google.android.gms"),
    ),
)

internal object ServiceCheckFingerprint : Fingerprint(
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.STATIC),
    returnType = "V",
    parameters = listOf("L", "I"),
    strings = listOf("Google Play Services not available"),
)

internal object CredentialProviderFrameworkImplFingerprint : Fingerprint(
    definingClass = "Landroidx/credentials/CredentialProviderFrameworkImpl;",
    name = "isAvailableOnDevice",
    returnType = "Z",
    parameters = emptyList(),
)

internal object GmsCoreSupportVendorFingerprint : Fingerprint(
    definingClass = GMS_CORE_EXTENSION_CLASS,
    name = "getGmsCoreVendorGroupId",
    returnType = "Ljava/lang/String;",
    parameters = emptyList(),
)
