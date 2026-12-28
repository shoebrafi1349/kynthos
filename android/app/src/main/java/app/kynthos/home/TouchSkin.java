package app.kynthos.home;

import app.kynthos.stream.nvstream.input.ControllerPacket;

/**
 * The look of the touch controls (round-9-stream-tools.html, frame 8: the skin picker). A skin is
 * a set of colours and a few shape choices; TouchPaint draws every control with one.
 */
enum TouchSkin {
    E1_GLASS("E1 glass"),
    MINIMAL("Minimal"),
    XBOX("Xbox"),
    PLAYSTATION("PlayStation");

    /** The Xbox and PlayStation skins carry their own brand colours; the other two follow the Kynthos tokens. */
    private static final int XBOX_HI = 0xCC3C8F3C;
    private static final int XBOX_LO = 0xCC1D4D1D;
    private static final int XBOX_PRESS_HI = 0xFF7BD87B;
    private static final int XBOX_PRESS_LO = 0xFF2F7A2F;
    private static final int PS_HI = 0xCC3B6FD4;
    private static final int PS_LO = 0xCC1C3570;
    private static final int PS_PRESS_HI = 0xFF7DA2F2;
    private static final int PS_PRESS_LO = 0xFF2A4FA8;
    private static final String[] PS_FACES = {"✕", "○", "□", "△"};

    final String label;

    TouchSkin(String label) {
        this.label = label;
    }

    /** The skin saved under {@code name}; an unknown or missing name gives the default. */
    static TouchSkin fromName(String name) {
        for (TouchSkin s : values()) {
            if (s.name().equals(name)) return s;
        }
        return E1_GLASS;
    }

    /** What TouchPaint needs to draw with a skin. Gradients run from the {@code Hi} to the {@code Lo} colour. */
    static final class Palette {
        final int fillHi;
        final int fillLo;
        final int stroke;
        final int text;
        final int pressHi;
        final int pressLo;
        final int pressStroke;
        final int glow;
        /** Corner radius of a rounded key, as a share of its short side. */
        final float radius;
        /** A, B, X, Y as drawn on the face buttons, or null to use the letters. */
        final String[] faces;

        Palette(int fillHi, int fillLo, int stroke, int text, int pressHi, int pressLo, int pressStroke, int glow,
                float radius, String[] faces) {
            this.fillHi = fillHi;
            this.fillLo = fillLo;
            this.stroke = stroke;
            this.text = text;
            this.pressHi = pressHi;
            this.pressLo = pressLo;
            this.pressStroke = pressStroke;
            this.glow = glow;
            this.radius = radius;
            this.faces = faces;
        }

        /** What to write on a gamepad button: the skin's face glyph for A, B, X, Y, else {@code fallback}. */
        String faceLabel(int flag, String fallback) {
            if (faces == null) return fallback;
            switch (flag) {
                case ControllerPacket.A_FLAG: return faces[0];
                case ControllerPacket.B_FLAG: return faces[1];
                case ControllerPacket.X_FLAG: return faces[2];
                case ControllerPacket.Y_FLAG: return faces[3];
                default: return fallback;
            }
        }
    }

    Palette palette(StreamStyle st) {
        switch (this) {
            case MINIMAL:
                return new Palette(StreamStyle.withAlpha(st.surface2, 235), StreamStyle.withAlpha(st.surface2, 235),
                        StreamStyle.withAlpha(st.muted, 150), st.text,
                        PhoneTheme.mix(st.surface2, st.text, 0.3f), PhoneTheme.mix(st.surface2, st.text, 0.22f),
                        st.text, 0, 0.18f, null);
            case XBOX:
                return new Palette(XBOX_HI, XBOX_LO, StreamStyle.withAlpha(XBOX_PRESS_HI, 150), st.text,
                        XBOX_PRESS_HI, XBOX_PRESS_LO, XBOX_PRESS_HI, StreamStyle.withAlpha(XBOX_PRESS_HI, 150), 0.3f, null);
            case PLAYSTATION:
                return new Palette(PS_HI, PS_LO, StreamStyle.withAlpha(PS_PRESS_HI, 150), st.text,
                        PS_PRESS_HI, PS_PRESS_LO, PS_PRESS_HI, StreamStyle.withAlpha(PS_PRESS_HI, 150), 0.3f, PS_FACES);
            default:
                return new Palette(StreamStyle.withAlpha(st.text, 41), StreamStyle.withAlpha(st.surface, 128),
                        StreamStyle.withAlpha(st.text, 71), StreamStyle.withAlpha(st.text, 235),
                        st.shine, StreamStyle.withAlpha(st.accentDeep, 190), st.accent,
                        StreamStyle.withAlpha(st.accent, 180), 0.24f, null);
        }
    }

    /** The two colours of the skin's dot in the picker (a flat colour when they match). */
    int[] swatch(StreamStyle st) {
        switch (this) {
            case MINIMAL:
                return new int[]{st.surface2, st.surface2};
            case XBOX:
                return new int[]{XBOX_PRESS_HI, XBOX_PRESS_LO};
            case PLAYSTATION:
                return new int[]{PS_PRESS_HI, PS_PRESS_LO};
            default:
                return new int[]{st.shine, st.accentDeep};
        }
    }
}
