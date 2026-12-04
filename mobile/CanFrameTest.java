package com.can.signal.lab;

public final class CanFrameTest {
    public static void main(String[] args) {
        CanFrame frame = CanFrame.parse("201 8 12 34 56 78 9A BC DE F0");
        if (frame == null || !frame.id.equals("201") || frame.data.length != 8 || !frame.hex().equals("12 34 56 78 9A BC DE F0")) {
            throw new AssertionError("standard ELM line parse failed");
        }
        CanFrame extended = CanFrame.parse("18DAF110 03 7E 00 00");
        if (extended == null || !extended.id.equals("18DAF110") || extended.data.length != 3) {
            throw new AssertionError("extended line parse failed");
        }
        if (CanFrame.parse("NO DATA") != null || CanFrame.parse("SEARCHING...") != null) {
            throw new AssertionError("noise filter failed");
        }
        System.out.println("CanFrameTest OK");
    }
}
