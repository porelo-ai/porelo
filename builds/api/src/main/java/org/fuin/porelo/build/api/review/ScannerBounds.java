package org.fuin.porelo.build.api.review;

/** Fixed raw-input and publication bounds shared by the scanner worker and its parent. */
public final class ScannerBounds {
    /** Maximum raw report bytes, including ignored content and whitespace. */
    public static final int INPUT_BYTES = 16 * 1024 * 1024;

    /** Maximum runs in a raw report. */
    public static final int RUNS = 16;

    /** Maximum results across every run, including pass and suppressed results. */
    public static final int RESULTS = 10_000;

    /** Existing profile limit on results per page. */
    public static final int PAGE_RESULTS = 100;

    /** Existing profile byte limit per page. */
    public static final int PAGE_BYTES = 1024 * 1024;

    /** Result pages plus one partial/empty tail per run: 116. Byte limits can refuse earlier. */
    public static final int PAGES = (RESULTS + PAGE_RESULTS - 1) / PAGE_RESULTS + RUNS;

    /** Serialized pages plus each NDJSON separator, with no independent larger allowance. */
    public static final long OUTPUT_BYTES = (long) PAGES * (PAGE_BYTES + 1);

    private ScannerBounds() {}
}
