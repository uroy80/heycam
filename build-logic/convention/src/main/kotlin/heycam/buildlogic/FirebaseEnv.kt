package heycam.buildlogic

/** Which Firebase project a release build talks to (`-Pheycam.firebaseEnv`, account-sync design §3.4); debug is always [DEV]. */
enum class FirebaseEnv(val folder: String) {
    DEV("firebaseDev"),
    PROD("firebaseProd"),
    ;

    companion object {
        const val PROPERTY = "heycam.firebaseEnv"

        fun of(property: String?): FirebaseEnv = when (property?.trim()?.lowercase()) {
            null, "prod" -> PROD
            "dev" -> DEV
            else -> throw IllegalArgumentException("$PROPERTY must be dev or prod, got '$property'")
        }
    }
}
