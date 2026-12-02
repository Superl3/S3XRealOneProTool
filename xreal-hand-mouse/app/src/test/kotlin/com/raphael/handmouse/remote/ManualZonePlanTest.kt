package com.raphael.handmouse.remote

import org.junit.Assert.*
import org.junit.Test

class ManualZonePlanTest {
    private val work=DexTasks.Bounds(0,0,1800,1000)
    private val config=FovZones.Config(centerWidth=50)
    private val min=FovZones.Minimum(400,400)
    private val slots=listOf(
        FovZones.Slot("L1",DexTasks.Bounds(0,0,450,500),0,0),
        FovZones.Slot("R1",DexTasks.Bounds(1350,0,1800,500),2,0),
        FovZones.Slot("L2",DexTasks.Bounds(0,500,450,1000),0,1),
        FovZones.Slot("R2",DexTasks.Bounds(1350,500,1800,1000),2,1))
    private fun task(id:Int,b:DexTasks.Bounds)=DexTasks.Task(id,2,"app"+id+"/.Activity",b,true)
    private fun plan(tasks:List<DexTasks.Task>,source:DexTasks.Task,key:String)=
        ManualZonePlan.plan(work,config,min,slots,tasks,source,key)
    @Test fun emptySlotMovesOnlySource() {
        val a=task(1,slots[0].content)
        val b=task(2,slots[1].content)
        assertEquals(listOf(ManualZonePlan.Move(a,slots[2].content)),plan(listOf(a,b),a,"L2")!!.moves)
    }
    @Test fun occupiedSlotSwapsOnlyTwoWindows() {
        val a=task(1,slots[0].content); val b=task(2,slots[1].content); val c=task(3,slots[2].content)
        val p=plan(listOf(a,b,c),a,"R1")!!
        assertEquals("SWAP",p.reason)
        assertEquals(listOf(ManualZonePlan.Move(b,slots[0].content),ManualZonePlan.Move(a,slots[1].content)),p.moves)
    }
    @Test fun sourceOutsideGridUsesAnEmptySlotForDisplacedApp() {
        val a=task(1,work); val b=task(2,slots[0].content)
        val p=plan(listOf(a,b),a,"L1")!!
        assertEquals("MOVE_OCCUPANT_TO_EMPTY",p.reason)
        assertEquals(slots[1].content,p.moves.first().destination)
    }
    @Test fun fullGridParksWithoutCoveringChosenSlot() {
        val a=task(1,work); val others=slots.mapIndexed { i,s -> task(i+2,s.content) }
        val p=plan(listOf(a)+others,a,"L1")!!
        assertEquals("PARK_OCCUPANT",p.reason)
        assertFalse(FovZones.intersects(p.moves.first().destination,slots[0].content))
        assertEquals(2,p.moves.size)
    }
    @Test fun fullGridKeepsDisplacedWindowOutsideReservedCenter() {
        val source = task(1, DexTasks.Bounds(470, 160, 1290, 850))
        val occupants = slots.mapIndexed { index, slot -> task(index + 2, slot.content) }
        val result = plan(listOf(source) + occupants, source, "R1")!!
        val parking = result.moves.first().destination

        assertEquals("PARK_OCCUPANT", result.reason)
        assertTrue(min.accepts(parking))
        assertFalse(FovZones.intersects(parking, FovZones.clearArea(work, config)))
        assertFalse(FovZones.intersects(parking, slots[1].content))
        assertFalse(slots.any { ManualZonePlan.belongs(parking, it.content) })
    }
    @Test fun sameZoneDoesNothing() {
        val a=task(1,slots[0].content)
        assertTrue(plan(listOf(a),a,"L1")!!.moves.isEmpty())
    }
    @Test fun multipleOccupantsAreNotArbitrarilyMoved() {
        val a=task(1,work); val b=task(2,slots[0].content); val c=task(3,slots[0].content)
        assertNull(plan(listOf(a,b,c),a,"L1"))
        assertEquals(listOf(ManualZonePlan.Move(b, slots[1].content)),
            plan(listOf(a,b,c),b,"R1")?.moves)
    }
    @Test fun previousCaptionOverlapStillRecognized() {
        val a=task(1,slots[2].content.copy(top=440)); val b=task(2,slots[1].content)
        assertEquals("SWAP",plan(listOf(a,b),a,"R1")!!.reason)
    }
    @Test fun configuredCountIsBoundedByMinimumRatherThanAppCount() {
        val layout=ManualZonePlan.layout(work,FovZones.Config(centerWidth=40),8,min)
        assertTrue(layout.feasible)
        assertEquals(layout.capacity,layout.slots.size)
    }
    @Test fun midpointMovesOnlyTheChosenWindowBetweenItsNeighbors() {
        val midpoints = ManualZonePlan.sideMidpoints(work, slots)
        assertEquals(listOf("LM", "RM"), midpoints.map { it.cell })
        assertEquals(DexTasks.Bounds(0,250,450,750), midpoints.first().content)
        val source = task(1, slots[1].content)
        val neighbors = listOf(task(2, slots[0].content), task(3, slots[2].content))
        val destinations = slots + midpoints
        val move = ManualZonePlan.plan(work, config, min, destinations, neighbors + source, source, "LM")
        assertEquals(listOf(ManualZonePlan.Move(source, midpoints.first().content)), move?.moves)
        val occupied = neighbors + source + task(4, midpoints.first().content)
        assertNull(ManualZonePlan.plan(work, config, min, destinations, occupied, source, "LM"))
    }

    @Test fun overlappingCaptionSettingsDoNotInvalidateTheLayout() {
        val first = ManualZonePlan.layout(work, config, 4, min)
        val second = ManualZonePlan.layout(work, config.copy(overlapPx=35, manualOverlap=true), 4, min)
        assertSame(first, second)
        assertNotEquals(first.slots, ManualZonePlan.layout(work, config.copy(centerWidth=40), 4, min).slots)
    }
}
