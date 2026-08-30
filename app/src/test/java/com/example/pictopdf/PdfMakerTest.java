package com.example.pictopdf;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class PdfMakerTest {

    @Test
    public void samplingDoesNotDropBelowRequiredFitSize() {
        assertEquals(1, PdfMaker.calcInSampleSize(4000, 3000, 2480, 3508));
    }

    @Test
    public void samplingUsesLargestSafePowerOfTwo() {
        assertEquals(2, PdfMaker.calcInSampleSize(8000, 6000, 2480, 3508));
    }

    @Test
    public void samplingKeepsSourceWhenTargetIsLarger() {
        assertEquals(1, PdfMaker.calcInSampleSize(1200, 800, 2480, 3508));
    }

    @Test
    public void samplingHandlesInvalidDimensionsSafely() {
        assertEquals(1, PdfMaker.calcInSampleSize(0, 3000, 2480, 3508));
        assertEquals(1, PdfMaker.calcInSampleSize(4000, 3000, 0, 3508));
    }

    @Test
    public void memoryEstimateDropsWhenSamplingIncreases() {
        long fullSize = PdfMaker.estimateDecodeWorkingMemoryBytes(8000, 6000, 1, false);
        long sampled = PdfMaker.estimateDecodeWorkingMemoryBytes(8000, 6000, 2, false);

        assertTrue(sampled < fullSize);
    }

    @Test
    public void memoryEstimateIncludesTemporaryRotationCopy() {
        long normal = PdfMaker.estimateDecodeWorkingMemoryBytes(4000, 3000, 1, false);
        long rotated = PdfMaker.estimateDecodeWorkingMemoryBytes(4000, 3000, 1, true);

        assertTrue(rotated > normal);
    }

    @Test
    public void memoryBudgetStopsOnlyAboveSafeFraction() {
        long oneHundredMb = 100L * 1024L * 1024L;
        long sixtyMb = 60L * 1024L * 1024L;

        assertFalse(PdfMaker.exceedsSafeMemoryBudget(sixtyMb, oneHundredMb, 0L));
        assertTrue(PdfMaker.exceedsSafeMemoryBudget(sixtyMb + 1L, oneHundredMb, 0L));
    }
}
