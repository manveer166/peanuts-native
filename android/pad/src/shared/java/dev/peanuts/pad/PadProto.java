package dev.peanuts.pad;

/**
 * What Peanuts Pad, the controller app on the phone, and the running game say to each other. The pad asks with a broadcast to the game's package (HELLO, once a
 * second until it is answered), which carries its Messenger and the place for the picture; the game answers there with a SurfacePackage of its own controls and
 * companion. Both apps are signed with one key, and PERMISSION (signature level, declared by both) keeps every other app out.
 */
public final class PadProto {
    private PadProto() {}

    /** After the game app's package name */
    public static final String HELLO = ".PAD_HELLO", PERMISSION = ".permission.PAD";
    /** HELLO's extra, a Bundle, and what is in it */
    public static final String ASK = "ask", TO = "to", TOKEN = "token", DISPLAY = "display", WIDTH = "w", HEIGHT = "h", TOP = "top";
    /** Game to pad: the picture (PICTURE, NAME; replyTo: the game), the game is on the phone's own screen, the game ended or let go */
    public static final int SHOWN = 1, ON_PHONE = 2, GONE = 3;
    /** Pad to game: left the screen, Back, a controller's key or stick that Android gave the pad's window (EVENT) */
    public static final int BYE = 11, BACK = 12, KEY = 13, MOTION = 14;
    public static final String PICTURE = "picture", NAME = "name", EVENT = "event";
}
