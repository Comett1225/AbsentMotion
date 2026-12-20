package app.absentmotion.physics

import kotlin.math.*

internal data class PVertex(val x:Double,val y:Double)
internal data class PhysicsContour(val points:List<PVertex>,val hole:Boolean=false)
internal data class PhysicsMesh(val parts:List<List<PVertex>>,val fallback:Boolean=false)
private fun turn(a:PVertex,b:PVertex,c:PVertex) = (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x)
private fun polyArea(poly:List<PVertex>) = abs(poly.indices.sumOf { i -> val a=poly[i];val b=poly[(i+1)%poly.size];a.x*b.y-b.x*a.y })/2
private fun validCoord(value:Double) = value.isFinite() && abs(value) <= 10_000_000.0

private data class MeshEdge(val a:PVertex,val b:PVertex,val ring:Int) {
    fun x(y:Double)=a.x+(y-a.y)*(b.x-a.x)/(b.y-a.y)
}
private fun hull(points:List<PVertex>):List<PVertex> {
    val sorted=points.distinct().sortedWith(compareBy<PVertex>{it.x}.thenBy { it.y })
    fun half(input:List<PVertex>):List<PVertex> {
        val out=ArrayList<PVertex>()
        for (p in input) { while(out.size>=2 && turn(out[out.size-2],out.last(),p)<=1e-9) out.removeAt(out.lastIndex); out+=p }
        return out
    }
    return if(sorted.size<3) emptyList() else half(sorted).dropLast(1)+half(sorted.asReversed()).dropLast(1)
}
internal fun physicsMesh(contours:List<PhysicsContour>,precision:Int=2):PhysicsMesh? {
    val points=contours.flatMap { it.points }
    if(points.size<3 || points.any { !validCoord(it.x) || !validCoord(it.y) }) return null
    val l=points.minOf { it.x };val r=points.maxOf { it.x };val t=points.minOf { it.y };val b=points.maxOf { it.y }
    if(r-l<1e-7 || b-t<1e-7) return null
    val box=listOf(PVertex(l,t),PVertex(r,t),PVertex(r,b),PVertex(l,b))
    val budget=128*precision.coerceIn(1,4)
    fun simple():PhysicsMesh {
        val polygon=if(points.size<=budget*4) hull(points) else box
        return PhysicsMesh(listOf(if(polygon.size in 3..64) polygon else box),fallback=true)
    }
    if(points.size>budget) return simple()
    val edges=contours.flatMapIndexed { j,c -> c.points.indices.mapNotNull { i ->
        val a=c.points[i]; val v=c.points[(i+1)%c.points.size]; if(a==v) null else MeshEdge(a,v,j)
    } }
    val breaks=points.mapTo(sortedSetOf()) { it.y }
    for(i in edges.indices) for(j in i+1 until edges.size) {
        val e=edges[i];val f=edges[j]
        val ux=e.b.x-e.a.x;val uy=e.b.y-e.a.y;val vx=f.b.x-f.a.x;val vy=f.b.y-f.a.y
        val den=ux*vy-uy*vx
        if(abs(den)<1e-9) continue
        val dx=f.a.x-e.a.x;val dy=f.a.y-e.a.y
        val u=(dx*vy-dy*vx)/den;val v=(dx*uy-dy*ux)/den
        if(u>1e-9 && u<1-1e-9 && v>1e-9 && v<1-1e-9) {
            if(e.ring==f.ring) return simple()
            breaks+=e.a.y+u*uy
            if(breaks.size>budget*2) return simple()
        }
    }
    val pieces=mutableListOf<List<PVertex>>()
    for((lo,hi) in breaks.zipWithNext()) {
        if(hi-lo<1e-8) continue
        val mid=(lo+hi)/2
        val crossings=edges.filter { mid>min(it.a.y,it.b.y) && mid<max(it.a.y,it.b.y) }.sortedBy { it.x(mid) }
        val inside=BooleanArray(contours.size)
        var positive=0;var negative=0;var left:MeshEdge?=null;var i=0
        while(i<crossings.size) {
            val edge=crossings[i];val at=edge.x(mid);val was=positive>0 && negative==0
            while(i<crossings.size && abs(crossings[i].x(mid)-at)<1e-8) {
                val ring=crossings[i++].ring
                inside[ring]=!inside[ring]
                val delta=if(inside[ring]) 1 else -1
                if(contours[ring].hole) negative+=delta else positive+=delta
            }
            val filled=positive>0 && negative==0
            if(!was && filled) left=edge
            else if(was && !filled && left!=null) {
                val poly=hull(listOf(PVertex(left.x(lo),lo),PVertex(edge.x(lo),lo),PVertex(edge.x(hi),hi),PVertex(left.x(hi),hi)))
                if(poly.size>=3 && polyArea(poly)>1e-8) pieces+=poly
                if(pieces.size>budget) return simple()
                left=null
            }
        }
    }
    return if(pieces.isEmpty()) null else PhysicsMesh(pieces)
}
