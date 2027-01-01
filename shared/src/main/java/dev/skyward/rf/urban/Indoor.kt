package dev.skyward.rf.urban

/** A real room or corridor from OpenStreetMap indoor tagging, in building local metres. */
data class IndoorRoom(
    val id: String,
    val kind: String,
    val label: String,
    val level: Int,
    val poly: List<Vec2>,
)

/** A real door, from an OpenStreetMap indoor node or short way. */
data class IndoorDoor(
    val id: String,
    val level: Int,
    val at: Vec2,
    val exterior: Boolean,
    val exit: Boolean = false,
)

/** Real stairs from OpenStreetMap indoor tagging. */
data class IndoorStairs(
    val id: String,
    val level: Int,
    val poly: List<Vec2>,
)

/**
 * Real site data of one building from OpenStreetMap: Simple Indoor Tagging
 * (`indoor=room|corridor|area|door|stairs`, `level=*`), the older `room=*` scheme,
 * `entrance=*` nodes and `amenity=parking` lots. Nothing here is generated: an empty map
 * means OpenStreetMap has no indoor or site data for it.
 */
data class IndoorMap(
    val buildingId: String,
    val rooms: List<IndoorRoom>,
    val doors: List<IndoorDoor>,
    val stairs: List<IndoorStairs>,
    val parking: List<List<Vec2>> = emptyList(),
) {
    val isEmpty: Boolean get() = rooms.isEmpty() && doors.isEmpty() && stairs.isEmpty()
    val minLevel: Int
        get() = (rooms.map { it.level } + doors.map { it.level } + stairs.map { it.level })
            .minOrNull() ?: 0
    val maxLevel: Int
        get() = (rooms.map { it.level } + doors.map { it.level } + stairs.map { it.level })
            .maxOrNull() ?: 0
}

data class IndoorState(
    val buildingId: String? = null,
    val loading: Boolean = false,
    val status: String = "",
    val map: IndoorMap? = null,
)
