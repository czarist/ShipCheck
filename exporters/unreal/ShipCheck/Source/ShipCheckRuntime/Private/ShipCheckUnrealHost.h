#pragma once

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include <string>

#include "CoreMinimal.h"
#include "Plain/Host.h"

class UGameInstance;
class UShipCheckSettings;

// What the runtime capture reads from Unreal (docs/exporters.md 13.6): every value a plain number or UTF-8 text, so the recorder
// never holds an engine type. Game thread, except Now.
class FShipCheckUnrealHost : public shipcheck::exporters::seam::Host
{
public:
	FShipCheckUnrealHost(const UShipCheckSettings* InSettings, UGameInstance* InInstance);

	// The package path of the map that was loaded last (a call of the map-load delegate).
	void SetMap(const std::string& InMap) { Map = InMap; }

	virtual std::int64_t Now() override;
	virtual bool DebugBuild() const override;
	virtual std::string DataFolder() const override;
	virtual std::string MapPath() override;
	virtual std::string Engine() const override;
	virtual std::string Stamp() override;
	virtual bool RawInput() const override;
	virtual std::int64_t Counter(const std::string& Source) override;
	virtual double Applied(const std::string& Action) override;

private:
	const UShipCheckSettings* Settings;
	UGameInstance* Instance;
	std::string Map;
};

#endif
