package app.absentmotion.engine

internal class PictureLoads {
    private val shown = HashSet<String>()
    private var missing: Set<String> = emptySet()

    @Synchronized fun installed(uri: String): Boolean = !shown.add(uri) || uri in missing

    @Synchronized fun removed(uri: String) { shown -= uri }

    @Synchronized fun settled(wanted: Collection<String>) { missing = wanted.filterTo(HashSet()) { it !in shown } }
}
