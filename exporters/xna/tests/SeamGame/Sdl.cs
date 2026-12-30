using System;
using System.Runtime.InteropServices;
#if SHIPCHECK_FNA
using SDL3;
#endif

/// <summary>
/// The few calls that put a virtual gamepad, key presses and mouse buttons into the game under test: SDL2 (the
/// library of MonoGame.Library.SDL, the one the framework itself uses; in the FNA build SDL3 through FNA's own bindings)
/// and, for the mouse, the XTEST extension of the X server, because the framework reads the server's own button state.
/// Test code only: nothing of it is in the exporter.
/// </summary>
internal static class Sdl
{
    [DllImport("libX11.so.6")] private static extern IntPtr XOpenDisplay(IntPtr name);
    [DllImport("libX11.so.6")] private static extern int XSync(IntPtr display, int discard);
    [DllImport("libXtst.so.6")] private static extern int XTestFakeButtonEvent(IntPtr display, uint button, int press, ulong delay);

    private static IntPtr joystick;
    private static IntPtr display;

    /// <summary>The left button of the X server's pointer.</summary>
    public static void Mouse(bool pressed)
    {
        if (display == IntPtr.Zero) display = XOpenDisplay(IntPtr.Zero);
        if (display == IntPtr.Zero) throw new InvalidOperationException("no X display");
        XTestFakeButtonEvent(display, 1, pressed ? 1 : 0, 0);
        XSync(display, 0);
    }

#if SHIPCHECK_FNA
    private static uint pad;

    /// <summary>A pad at rest: sticks centred, triggers (full-range axes on a virtual pad) released.</summary>
    public static unsafe void AttachPad()
    {
        var wanted = new SDL.SDL_VirtualJoystickDesc
        {
            version = (uint)sizeof(SDL.SDL_VirtualJoystickDesc),  // what SDL_INIT_INTERFACE writes
            type = (ushort)SDL.SDL_JoystickType.SDL_JOYSTICK_TYPE_GAMEPAD,
            naxes = 6,
            nbuttons = 15,
        };
        pad = SDL.SDL_AttachVirtualJoystick(ref wanted);
        if (pad == 0) throw new InvalidOperationException("no virtual joystick: " + SDL.SDL_GetError());
        joystick = SDL.SDL_OpenJoystick(pad);
        if (joystick == IntPtr.Zero) throw new InvalidOperationException("the virtual joystick did not open");
        Axis(4, short.MinValue);
        Axis(5, short.MinValue);
    }

    /// <summary>The pad is unplugged; the framework learns of it in its next event loop.</summary>
    public static void DetachPad()
    {
        if (!SDL.SDL_DetachVirtualJoystick(pad)) throw new InvalidOperationException("the virtual joystick did not detach");
        SDL.SDL_UpdateJoysticks();
    }

    /// <summary>Axes 0 to 3 are the sticks (SDL's Y points down), 4 and 5 the triggers.</summary>
    public static void Axis(int axis, short value)
    {
        SDL.SDL_SetJoystickVirtualAxis(joystick, axis, value);
        SDL.SDL_UpdateJoysticks();
    }

    public static void Button(int button, bool pressed)
    {
        SDL.SDL_SetJoystickVirtualButton(joystick, button, pressed);
        SDL.SDL_UpdateJoysticks();
    }

    /// <summary>A key event for a letter; the framework reads it in its next event loop.</summary>
    public static void Key(char letter, bool pressed)
    {
        var sent = new SDL.SDL_Event();
        sent.type = (uint)(pressed ? SDL.SDL_EventType.SDL_EVENT_KEY_DOWN : SDL.SDL_EventType.SDL_EVENT_KEY_UP);
        sent.key.scancode = SDL.SDL_Scancode.SDL_SCANCODE_Z;
        sent.key.key = letter;
        sent.key.down = pressed;
        SDL.SDL_PushEvent(ref sent);
    }
#else
    private const string Library = "libSDL2-2.0.so.0";
    private const int GameController = 1;

    [DllImport(Library)] private static extern int SDL_JoystickAttachVirtual(int type, int axes, int buttons, int hats);
    [DllImport(Library)] private static extern IntPtr SDL_JoystickOpen(int index);
    [DllImport(Library)] private static extern int SDL_JoystickDetachVirtual(int index);
    [DllImport(Library)] private static extern int SDL_JoystickSetVirtualAxis(IntPtr joystick, int axis, short value);
    [DllImport(Library)] private static extern int SDL_JoystickSetVirtualButton(IntPtr joystick, int button, byte value);
    [DllImport(Library)] private static extern void SDL_JoystickUpdate();
    [DllImport(Library)] private static extern int SDL_PushEvent(byte[] sdlEvent);

    private static int pad;

    /// <summary>A pad at rest: sticks centred, triggers (full-range axes on a virtual pad) released.</summary>
    public static void AttachPad()
    {
        pad = SDL_JoystickAttachVirtual(GameController, 6, 15, 0);
        if (pad < 0) throw new InvalidOperationException("no virtual joystick");
        joystick = SDL_JoystickOpen(pad);
        if (joystick == IntPtr.Zero) throw new InvalidOperationException("the virtual joystick did not open");
        Axis(4, short.MinValue);
        Axis(5, short.MinValue);
    }

    /// <summary>The pad is unplugged; the framework learns of it in its next event loop.</summary>
    public static void DetachPad()
    {
        if (SDL_JoystickDetachVirtual(pad) != 0) throw new InvalidOperationException("the virtual joystick did not detach");
        SDL_JoystickUpdate();
    }

    /// <summary>Axes 0 to 3 are the sticks (SDL's Y points down), 4 and 5 the triggers.</summary>
    public static void Axis(int axis, short value)
    {
        SDL_JoystickSetVirtualAxis(joystick, axis, value);
        SDL_JoystickUpdate();
    }

    public static void Button(int button, bool pressed)
    {
        SDL_JoystickSetVirtualButton(joystick, button, (byte)(pressed ? 1 : 0));
        SDL_JoystickUpdate();
    }

    /// <summary>An SDL_KeyboardEvent for a letter; the framework reads it in its next event loop.</summary>
    public static void Key(char letter, bool pressed)
    {
        var data = new byte[64];
        BitConverter.GetBytes(pressed ? 0x300u : 0x301u).CopyTo(data, 0);  // type: key down or up
        data[12] = (byte)(pressed ? 1 : 0);                                // state
        BitConverter.GetBytes((int)letter).CopyTo(data, 20);               // keysym.sym
        SDL_PushEvent(data);
    }
#endif
}
