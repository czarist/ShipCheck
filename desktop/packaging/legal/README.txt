ShipCheck: licenses of what this installation contains
=======================================================

LICENSE.txt                  ShipCheck itself (MIT).
THIRD_PARTY_NOTICES.md       Every third-party component of the product with its version and
                             license: the Electron shell, the backend libraries, the Java runtime
                             and the PostgreSQL programs and their libraries.
POSTGRESQL-LICENSE.txt       The license of the PostgreSQL programs in backend/postgres.

Other license texts, next to the programs they belong to:

  LICENSE and LICENSES.chromium.html (beside the ShipCheck program, two folders up from here
      on Windows and on Linux): Electron and the Chromium components
      bundled in it, with the license of each.
  backend/jre/legal/           The Java runtime (Azul Zulu Community 27.0.1.1, built from OpenJDK 27; GPL
                               version 2 with the Classpath Exception, see legal/java.base/LICENSE and
                               ASSEMBLY_EXCEPTION) and, per module, the licenses of what it bundles.
                               The runtime is linked, not modified. Its source code is published by
                               OpenJDK (https://openjdk.org, https://github.com/openjdk/jdk) and by Azul
                               (https://www.azul.com/products/core/openjdk-community/).

The Windows installation also carries the Microsoft Visual C++ runtime (vcruntime140.dll,
vcruntime140_1.dll, msvcp140.dll) in backend/jre/bin and next to the PostgreSQL programs in
backend/postgres/bin. They are redistributed unmodified under Microsoft's redistribution terms for the
Visual C++ runtime files (https://learn.microsoft.com/en-us/cpp/windows/redistributing-visual-cpp-files).

The PostgreSQL programs are the binaries published by the zonky embedded-postgres-binaries project
(https://github.com/zonkyio/embedded-postgres-binaries, Apache License 2.0 for the packaging) built from
the PostgreSQL source. They are unmodified. The libraries they carry (OpenSSL, ICU, libxml2, libxslt,
zlib, liblzma, libossp-uuid on Linux; OpenSSL, ICU, libxml2, libxslt, zlib, zstd, lz4, libcurl, libiconv and
libintl on Windows) are listed in THIRD_PARTY_NOTICES.md. libiconv and libintl (GNU, LGPL 2.1 or later)
are separate DLLs that the PostgreSQL programs load: replacing them with another build of the same
libraries is possible, their source is published by the GNU project (https://www.gnu.org/software/libiconv,
https://www.gnu.org/software/gettext).
