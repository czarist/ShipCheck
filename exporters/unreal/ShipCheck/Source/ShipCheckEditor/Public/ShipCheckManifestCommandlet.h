#pragma once

#include "CoreMinimal.h"
#include "Commandlets/Commandlet.h"
#include "ShipCheckManifestCommandlet.generated.h"

// The build manifest entry point (docs/exporters.md 3.1, 13.6, EX-33). The developer's CI runs it after packaging, signing and
// installer steps, so the folder is final:
//   UnrealEditor-Cmd <project>.uproject -run=ShipCheckManifest -ShipCheckBuild=<folder> [-ShipCheckPlatform=<id>]
//       [-ShipCheckName=<text>] [-ShipCheckVersion=<text>]
// The exit code is 0 when the manifest was written, 1 when it was refused (nothing was written) and 2 for a wrong argument.
// There is no automatic hook after packaging: the author knows no stable one.
UCLASS()
class UShipCheckManifestCommandlet : public UCommandlet
{
	GENERATED_BODY()

public:
	UShipCheckManifestCommandlet();

	virtual int32 Main(const FString& Params) override;
};
