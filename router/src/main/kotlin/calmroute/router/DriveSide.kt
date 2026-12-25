package calmroute.router

enum class DriveSide {
    LEFT, RIGHT;

    /** +1 when right turns cross oncoming traffic, -1 when left turns do. */
    val crossSign: Int get() = if (this == LEFT) 1 else -1

    companion object {
        private val leftDriving = (
            "GB IE IM JE GG MT CY AU NZ PG FJ SB TO WS KI NR TV CK NU TK NF PN IN PK BD LK NP BT MV " +
                "JP HK MO TH MY SG BN ID TL ZA NA BW ZW ZM MW MZ TZ KE UG LS SZ MU SC SH " +
                "JM BB TT BS AG DM GD KN LC VC GY SR BM KY TC VG VI AI MS FK CC CX"
            ).split(" ").toSet()

        fun forCountry(iso2: String) = if (iso2.uppercase() in leftDriving) LEFT else RIGHT
    }
}
