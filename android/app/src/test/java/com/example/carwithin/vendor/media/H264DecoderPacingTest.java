package com.example.carwithin.vendor.media;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class H264DecoderPacingTest {
    @Test public void fastConversionKeepsStartBasedCadence() {
        assertEquals(100, H264Decoder.renderAnchorNs(100, 130, 31));
        assertEquals(100, H264Decoder.renderAnchorNs(100, 158, 0));
    }

    @Test public void slowConversionAllowsReaderToCatchUp() {
        assertEquals(131, H264Decoder.renderAnchorNs(100, 131, 31));
        assertEquals(158, H264Decoder.renderAnchorNs(100, 158, 31));
    }
}
