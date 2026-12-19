using System;

// The entry point of the class-rule script; the rule itself is `Gate.Run` (Gate.cs), which the tests drive too.
internal static class Program
{
    private static int Main(string[] args)
    {
        return Gate.Run(args, Console.Out, Console.Error);
    }
}
