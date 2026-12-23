#pragma once

#include "CoreMinimal.h"
#include "EditorPlain/UiRun.h"

class UShipCheckSettings;

// Reads one widget Blueprint class into node records (docs/exporters.md 13.6): the widget is created in the editor world, laid
// out by Slate at the size of the viewport (never drawn, nothing saved, no asset modified), and its UMG widgets are listed in
// tree order, a parent before its children, with the class chain, the visibility, the box, the colours and the text the format
// needs. No decision is taken here: the class table, the marks and every rule are the core's. Layout at scale 1: the project's
// DPI scale curve is not applied (a checklist step compares the boxes with the Designer).
class FShipCheckWidgetReader : public shipcheck::exporters::seam::ScreenReader
{
public:
	explicit FShipCheckWidgetReader(const UShipCheckSettings* InSettings);

	virtual bool Read(const std::string& Scene, int Width, int Height, int Frames, std::vector<shipcheck::exporters::Node>& Nodes,
					  std::vector<shipcheck::exporters::Node>& Next, std::vector<shipcheck::exporters::Value>& Problems) override;

private:
	const UShipCheckSettings* Settings;
};
