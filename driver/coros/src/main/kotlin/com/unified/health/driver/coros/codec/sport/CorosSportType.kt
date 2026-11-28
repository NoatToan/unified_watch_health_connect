package com.unified.health.driver.coros.codec.sport

/**
 * `CRSLEnumDefine.EnumSportType.CRSLSportType` (sport type code, block 128 offset 130 / block 135
 * base offset 56 / `FieldType.FIELD_TYPE_SPORT_TYPE`=4) and the kind mapping that selects a sport
 * block's kind-specific trailer layout (`D_sport_blocks.md` §7 [V]).
 */
internal object CorosSportType {

    /** Sport kinds this driver can decode a lap trailer for (`D_sport_blocks.md` §3 "Run trailer"). */
    const val KIND_RUN = 1
    const val KIND_BIKE = 2
    const val KIND_SWIM = 3
    const val KIND_SKI = 5
    const val KIND_STRENGTH = 6
    const val KIND_ROW = 7
    const val KIND_FISH = 8
    const val KIND_OUTDOOR_CLIMB = 9
    const val KIND_HYROX = 10

    /**
     * `sportdata_kind_from_crsltype`: `table[type/100 - 2]` with `table =
     * {2,3,1,5,2,7,1,1,1,1,10}` plus the listed specials (§7 [V] `N:0x6b069c`). Integer division by
     * 100 matches the native code's own bucketing; out-of-table results fall back to [KIND_RUN]
     * ("everything else, incl. >= 1300"), never an unmapped/crashing kind.
     */
    fun kindOf(sportType: Int): Int = when {
        sportType in 105..106 || sportType in 400..401 || sportType in 800..801 -> KIND_RUN
        sportType in 200..299 || sportType in 600..699 -> KIND_BIKE
        sportType == 402 || sportType == 901 -> KIND_STRENGTH
        sportType in 300..399 -> KIND_SWIM
        sportType == 802 -> KIND_OUTDOOR_CLIMB
        sportType in 0..8 -> KIND_FISH
        sportType in 700..799 -> KIND_ROW
        sportType in 1200..1299 -> KIND_HYROX
        else -> {
            val bucket = sportType / 100 - 2
            KIND_TABLE.getOrNull(bucket) ?: KIND_RUN
        }
    }

    private val KIND_TABLE = intArrayOf(2, 3, 1, 5, 2, 7, 1, 1, 1, 1, 10)

    /**
     * Canonical `lower_snake_case` sport name for [HealthRecord.Workout.sport]'s own contract
     * ("Vendor sport name/code normalised to lower_snake_case, e.g. `running`"). Falls back to
     * `coros_sport_<code>` for any code not in this table — not necessarily every value listed in
     * spec D §7 is mapped yet, but no code ever throws or produces a blank string.
     */
    fun canonicalName(sportType: Int): String = NAMES[sportType] ?: "coros_sport_$sportType"

    private val NAMES: Map<Int, String> = mapOf(
        0 to "unknown",
        100 to "outdoor_run",
        101 to "indoor_run",
        102 to "trail_run",
        103 to "track_run",
        104 to "hike",
        105 to "mountain_climb",
        106 to "multi_pitch",
        200 to "outdoor_bike",
        201 to "indoor_bike",
        202 to "e_bike",
        203 to "gravel_bike",
        204 to "mountain_bike",
        205 to "e_mountain_bike",
        299 to "helmet_bike",
        300 to "pool_swim",
        301 to "open_water",
        400 to "gym_cardio",
        401 to "gps_cardio",
        402 to "strength",
        500 to "doubleboard",
        501 to "snowboard",
        502 to "cross_country_ski",
        503 to "alpine_touring",
        600 to "fighter",
        700 to "row",
        701 to "indoor_row",
        702 to "kayak",
        704 to "sup",
        705 to "wind_surfing",
        706 to "speed_surfing",
        800 to "single_pitch",
        801 to "bouldering",
        802 to "outdoor_climb",
        900 to "walk",
        901 to "jump_rope",
        902 to "climb_stairs",
        903 to "elliptical",
        904 to "yoga",
        905 to "pilates",
        906 to "boxing",
        1000 to "badminton",
        1001 to "pingpong",
        1002 to "basketball",
        1003 to "soccer",
        1004 to "pickleball",
        1005 to "tennis",
        1006 to "padel",
        1100 to "frisbee",
        1101 to "skateboard",
        1200 to "hybrid_fitness",
        9999 to "custom_common",
        10000 to "triathlon",
        10001 to "free_combine",
        10002 to "climb_ski",
        25301 to "track_route",
        65534 to "not_sport_info",
        65535 to "all",
    )
}
