package id.ai.aria.feature.chat

/**
 * Diagnostic-only scroll instrumentation for the split-reply jump experiment.
 *
 * Events are stored in a preallocated ring buffer. The hot path writes only
 * primitive fields into an existing event object: no string formatting, no
 * Logcat, and no raw chat content. Row keys and markdown are represented by
 * FNV-1a hashes so a dump can be shared without leaking the conversation.
 */
class ScrollProbe(
    private val capacity: Int = DEFAULT_CAPACITY,
    initialImmediate: Boolean = true,
) {
    private class Event {
        var seq: Int = 0
        var tNanos: Long = 0L
        var type: Int = 0
        var immediate: Boolean = false
        var i1: Int = 0
        var i2: Int = 0
        var i3: Int = 0
        var i4: Int = 0
        var i5: Int = 0
        var i6: Int = 0
        var i7: Int = 0
        var i8: Int = 0
        var h1: Long = 0L
        var h2: Long = 0L
    }

    private val events = Array(capacity) { Event() }
    private var writeIndex = 0
    private var size = 0
    private var nextSeq = 1
    private var dropped = 0
    private var nextSlotId = 1

    var immediate: Boolean = initialImmediate
        private set
    val firstImmediate: Boolean = initialImmediate
    var session: Int = 1
        private set

    private var lastRowsSize = Int.MIN_VALUE
    private var lastNewestRowHash = Long.MIN_VALUE

    init {
        require(capacity > 0) { "capacity must be positive" }
        record(TYPE_MODE, nowNanos(), i1 = session, i2 = if (firstImmediate) 1 else 0)
    }

    @Synchronized
    fun nextSlotId(): Int = nextSlotId++

    @Synchronized
    fun reset(immediate: Boolean) {
        this.immediate = immediate
        session++
        writeIndex = 0
        size = 0
        nextSeq = 1
        dropped = 0
        lastRowsSize = Int.MIN_VALUE
        lastNewestRowHash = Long.MIN_VALUE
        record(TYPE_MODE, nowNanos(), i1 = session, i2 = if (firstImmediate) 1 else 0)
    }

    @Synchronized
    fun mark(code: Int = 1) {
        record(TYPE_MARK, nowNanos(), i1 = code, i2 = session)
    }

    @Synchronized
    fun frame(
        tNanos: Long,
        firstVisibleIndex: Int,
        firstVisibleOffset: Int,
        totalItems: Int,
        isScrollInProgress: Boolean,
        visibleCount: Int,
        lastVisibleIndex: Int,
        firstVisibleSize: Int,
        lastVisibleSize: Int,
        firstVisibleKeyHash: Long,
        lastVisibleKeyHash: Long,
    ) {
        record(
            TYPE_FRAME,
            tNanos,
            i1 = firstVisibleIndex,
            i2 = firstVisibleOffset,
            i3 = totalItems,
            i4 = if (isScrollInProgress) 1 else 0,
            i5 = visibleCount,
            i6 = lastVisibleIndex,
            i7 = firstVisibleSize,
            i8 = lastVisibleSize,
            h1 = firstVisibleKeyHash,
            h2 = lastVisibleKeyHash,
        )
    }

    @Synchronized
    fun rowEnter(slotId: Int, rowType: Int, segmentIndex: Int, keyHash: Long) {
        record(TYPE_ROW_ENTER, nowNanos(), i1 = slotId, i2 = rowType, i3 = segmentIndex, h1 = keyHash)
    }

    @Synchronized
    fun rowExit(slotId: Int, rowType: Int, segmentIndex: Int, keyHash: Long) {
        record(TYPE_ROW_EXIT, nowNanos(), i1 = slotId, i2 = rowType, i3 = segmentIndex, h1 = keyHash)
    }

    @Synchronized
    fun rowHeight(slotId: Int, rowType: Int, segmentIndex: Int, heightPx: Int, keyHash: Long) {
        record(
            TYPE_ROW_HEIGHT,
            nowNanos(),
            i1 = slotId,
            i2 = rowType,
            i3 = segmentIndex,
            i4 = heightPx,
            h1 = keyHash,
        )
    }

    @Synchronized
    fun markdownState(
        slotId: Int,
        blockIndex: Int,
        stateCode: Int,
        requestedHash: Long,
        displayedHash: Long,
        requestedLength: Int,
        displayedLength: Int,
    ) {
        record(
            TYPE_MARKDOWN,
            nowNanos(),
            i1 = slotId,
            i2 = blockIndex,
            i3 = stateCode,
            i4 = requestedLength,
            i5 = displayedLength,
            h1 = requestedHash,
            h2 = displayedHash,
        )
    }

    @Synchronized
    fun anchorHold(changePx: Int, pendingPx: Int, shiftPx: Int, atBottom: Boolean) {
        record(
            TYPE_ANCHOR_HOLD,
            nowNanos(),
            i1 = changePx,
            i2 = pendingPx,
            i3 = shiftPx,
            i4 = if (atBottom) 1 else 0,
        )
    }

    @Synchronized
    fun anchorDispatch(deltaPx: Int, pendingBeforePx: Int) {
        record(TYPE_ANCHOR_DISPATCH, nowNanos(), i1 = deltaPx, i2 = pendingBeforePx)
    }

    @Synchronized
    fun rowsChanged(rowsSize: Int, newestRowKeyHash: Long) {
        if (rowsSize == lastRowsSize && newestRowKeyHash == lastNewestRowHash) return
        lastRowsSize = rowsSize
        lastNewestRowHash = newestRowKeyHash
        record(TYPE_ROWS, nowNanos(), i1 = rowsSize, h1 = newestRowKeyHash)
    }

    @Synchronized
    fun dump(): String {
        val out = StringBuilder(size * 112 + 512)
        out.append("ARIA_SCROLL_PROBE v1")
            .append(" session=").append(session)
            .append(" immediate=").append(if (immediate) "on" else "off")
            .append(" firstImmediate=").append(if (firstImmediate) "on" else "off")
            .append(" capacity=").append(capacity)
            .append(" events=").append(size)
            .append(" dropped=").append(dropped)
            .append('\n')
        out.append("# t=monotonic_nanos; hashes are FNV-1a64 hex; no raw chat text\n")
        val start = if (size < capacity) 0 else writeIndex
        var firstT = 0L
        for (offset in 0 until size) {
            val event = events[(start + offset) % capacity]
            if (offset == 0) firstT = event.tNanos
            appendEvent(out, event, firstT)
        }
        return out.toString()
    }

    private fun record(
        type: Int,
        tNanos: Long,
        i1: Int = 0,
        i2: Int = 0,
        i3: Int = 0,
        i4: Int = 0,
        i5: Int = 0,
        i6: Int = 0,
        i7: Int = 0,
        i8: Int = 0,
        h1: Long = 0L,
        h2: Long = 0L,
    ) {
        val event = events[writeIndex]
        event.seq = nextSeq++
        event.tNanos = tNanos
        event.type = type
        event.immediate = immediate
        event.i1 = i1
        event.i2 = i2
        event.i3 = i3
        event.i4 = i4
        event.i5 = i5
        event.i6 = i6
        event.i7 = i7
        event.i8 = i8
        event.h1 = h1
        event.h2 = h2
        writeIndex = (writeIndex + 1) % capacity
        if (size < capacity) size++ else dropped++
    }

    private fun appendEvent(out: StringBuilder, event: Event, firstT: Long) {
        out.append(event.seq)
            .append(" t=").append(event.tNanos)
            .append(" dtMs=").append((event.tNanos - firstT) / 1_000_000L)
            .append(" imm=").append(if (event.immediate) 1 else 0)
            .append(' ')
        when (event.type) {
            TYPE_MODE -> out.append("MODE session=").append(event.i1)
                .append(" firstImmediate=").append(if (event.i2 == 1) "on" else "off")
            TYPE_MARK -> out.append("MARK code=").append(event.i1).append(" session=").append(event.i2)
            TYPE_FRAME -> out.append("FRAME first=").append(event.i1)
                .append(" offset=").append(event.i2)
                .append(" total=").append(event.i3)
                .append(" scrolling=").append(event.i4)
                .append(" visible=").append(event.i5)
                .append(" last=").append(event.i6)
                .append(" firstSize=").append(event.i7)
                .append(" lastSize=").append(event.i8)
                .append(" firstKey=").append(hex(event.h1))
                .append(" lastKey=").append(hex(event.h2))
            TYPE_ROW_ENTER -> appendRow(out, "ROW_ENTER", event)
            TYPE_ROW_EXIT -> appendRow(out, "ROW_EXIT", event)
            TYPE_ROW_HEIGHT -> appendRow(out, "ROW_HEIGHT", event).append(" height=").append(event.i4)
            TYPE_MARKDOWN -> out.append("MARKDOWN slot=").append(event.i1)
                .append(" block=").append(event.i2)
                .append(" state=").append(
                    when (event.i3) {
                        MD_LOADING -> "loading"
                        MD_SUCCESS -> "success"
                        MD_ERROR -> "error"
                        else -> "unknown"
                    },
                )
                .append(" reqLen=").append(event.i4)
                .append(" shownLen=").append(event.i5)
                .append(" reqHash=").append(hex(event.h1))
                .append(" shownHash=").append(hex(event.h2))
                .append(" match=").append(if (event.h1 == event.h2) 1 else 0)
            TYPE_ANCHOR_HOLD -> out.append("ANCHOR_HOLD change=").append(event.i1)
                .append(" pending=").append(event.i2)
                .append(" shift=").append(event.i3)
                .append(" atBottom=").append(event.i4)
            TYPE_ANCHOR_DISPATCH -> out.append("ANCHOR_DISPATCH delta=").append(event.i1)
                .append(" pendingBefore=").append(event.i2)
            TYPE_ROWS -> out.append("ROWS size=").append(event.i1)
                .append(" newestKey=").append(hex(event.h1))
            else -> out.append("UNKNOWN type=").append(event.type)
        }
        out.append('\n')
    }

    private fun appendRow(out: StringBuilder, name: String, event: Event): StringBuilder =
        out.append(name)
            .append(" slot=").append(event.i1)
            .append(" rowType=").append(event.i2)
            .append(" seg=").append(event.i3)
            .append(" key=").append(hex(event.h1))

    private fun hex(value: Long): String = value.toULong().toString(16).padStart(16, '0')

    companion object {
        const val DEFAULT_CAPACITY = 4096

        const val ROW_USER = 1
        const val ROW_COMPACTION = 2
        const val ROW_LOAD_EARLIER = 3
        const val ROW_WHOLE_REPLY = 4
        const val ROW_SEGMENT_AVATAR = 10
        const val ROW_SEGMENT_TEXT = 11
        const val ROW_SEGMENT_WORK = 12
        const val ROW_SEGMENT_APPROVAL = 13
        const val ROW_SEGMENT_MEDIA = 14
        const val ROW_SEGMENT_CHART = 15
        const val ROW_SEGMENT_DIAGRAM = 16
        const val ROW_SEGMENT_ERROR = 17
        const val ROW_SEGMENT_WAITING = 18
        const val ROW_SEGMENT_BUTTONS = 19
        const val ROW_SEGMENT_SUGGESTIONS = 20
        const val ROW_SEGMENT_CHANGES = 21
        const val ROW_SEGMENT_FOOTER = 22
        const val ROW_SEGMENT_RETRY = 23

        const val MD_LOADING = 0
        const val MD_SUCCESS = 1
        const val MD_ERROR = 2

        private const val TYPE_MODE = 1
        private const val TYPE_MARK = 2
        private const val TYPE_FRAME = 3
        private const val TYPE_ROW_ENTER = 4
        private const val TYPE_ROW_EXIT = 5
        private const val TYPE_ROW_HEIGHT = 6
        private const val TYPE_MARKDOWN = 7
        private const val TYPE_ANCHOR_HOLD = 8
        private const val TYPE_ANCHOR_DISPATCH = 9
        private const val TYPE_ROWS = 10

        fun nowNanos(): Long = System.nanoTime()

        fun hash(text: String): Long {
            var result = FNV_OFFSET
            for (char in text) {
                result = result xor char.code.toLong()
                result *= FNV_PRIME
            }
            return result
        }

        private const val FNV_OFFSET: Long = -3750763034362895579L // 0xcbf29ce484222325
        private const val FNV_PRIME: Long = 1099511628211L // 0x100000001b3
    }
}

fun ChatRow.probeType(): Int = when (this) {
    is ChatRow.User -> ScrollProbe.ROW_USER
    is ChatRow.Compaction -> ScrollProbe.ROW_COMPACTION
    is ChatRow.LoadEarlier -> ScrollProbe.ROW_LOAD_EARLIER
    is ChatRow.WholeReply -> ScrollProbe.ROW_WHOLE_REPLY
    is ChatRow.Segment -> when (segment) {
        ReplySegment.Avatar -> ScrollProbe.ROW_SEGMENT_AVATAR
        is ReplySegment.Text -> ScrollProbe.ROW_SEGMENT_TEXT
        is ReplySegment.Work -> ScrollProbe.ROW_SEGMENT_WORK
        is ReplySegment.Approval -> ScrollProbe.ROW_SEGMENT_APPROVAL
        is ReplySegment.Media -> ScrollProbe.ROW_SEGMENT_MEDIA
        is ReplySegment.Chart -> ScrollProbe.ROW_SEGMENT_CHART
        is ReplySegment.Diagram -> ScrollProbe.ROW_SEGMENT_DIAGRAM
        is ReplySegment.Error -> ScrollProbe.ROW_SEGMENT_ERROR
        ReplySegment.Waiting -> ScrollProbe.ROW_SEGMENT_WAITING
        is ReplySegment.Retry -> ScrollProbe.ROW_SEGMENT_RETRY
        is ReplySegment.Buttons -> ScrollProbe.ROW_SEGMENT_BUTTONS
        is ReplySegment.Suggestions -> ScrollProbe.ROW_SEGMENT_SUGGESTIONS
        ReplySegment.ChangesBlock -> ScrollProbe.ROW_SEGMENT_CHANGES
        ReplySegment.Footer -> ScrollProbe.ROW_SEGMENT_FOOTER
    }
}

fun ChatRow.probeSegmentIndex(): Int = (this as? ChatRow.Segment)?.segmentIndex ?: -1
