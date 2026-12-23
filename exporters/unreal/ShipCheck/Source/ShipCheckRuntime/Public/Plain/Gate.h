#pragma once

// The release guard at compile time (docs/exporters.md 13.6, EX-13): the capture code of the runtime module exists in a build
// that is not Shipping, and in a Shipping build only when the developer set the opt-in define (the Build.cs does that from an
// explicit environment variable). The calls a game makes stay in every build, as no-ops. A file that is built outside Unreal
// (the seam tests) has no UE_BUILD_SHIPPING and so has the capture.
// Two limits, both documented in the README and in step U18 of docs/manual-tests.md: the guard looks at UE_BUILD_SHIPPING only, so a
// Test build (UE_BUILD_TEST) keeps the capture and is not covered by it; and a -DSHIPCHECK_CAPTURE=0 or =1 given to the compiler
// overrides the whole decision (the #ifndef below); a developer must not set it.
#ifndef SHIPCHECK_CAPTURE
#if defined(UE_BUILD_SHIPPING) && UE_BUILD_SHIPPING && !(defined(SHIPCHECK_RELEASE_CAPTURE) && SHIPCHECK_RELEASE_CAPTURE)
#define SHIPCHECK_CAPTURE 0
#else
#define SHIPCHECK_CAPTURE 1
#endif
#endif
