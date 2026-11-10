# kotlinx.serialization is only used through JsonElement (no reflection, no @Serializable) → no rules needed.
# OkHttp ships consumer rules.
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
