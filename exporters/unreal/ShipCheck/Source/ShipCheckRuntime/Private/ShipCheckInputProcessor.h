#pragma once

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include "CoreMinimal.h"
#include "Framework/Application/IInputProcessor.h"

namespace shipcheck
{
	namespace exporters
	{
		namespace seam
		{
			class Recorder;
		}
	}
}

// The raw input of the session (docs/exporters.md 13.6, EX-35): a Slate input pre-processor sees every event before any widget,
// also the ones a widget consumes, and never consumes one itself. It only translates the engine's key name, device number and
// value into the call of the recorder; the table of sources and the mapping are the core's and the seam's plain code.
class FShipCheckInputProcessor : public IInputProcessor
{
public:
	explicit FShipCheckInputProcessor(shipcheck::exporters::seam::Recorder* InRecorder);

	virtual void Tick(const float DeltaTime, FSlateApplication& SlateApp, TSharedRef<ICursor> Cursor) override;
	virtual bool HandleKeyDownEvent(FSlateApplication& SlateApp, const FKeyEvent& InKeyEvent) override;
	virtual bool HandleKeyUpEvent(FSlateApplication& SlateApp, const FKeyEvent& InKeyEvent) override;
	virtual bool HandleAnalogInputEvent(FSlateApplication& SlateApp, const FAnalogInputEvent& InAnalogInputEvent) override;
	virtual bool HandleMouseButtonDownEvent(FSlateApplication& SlateApp, const FPointerEvent& MouseEvent) override;
	virtual bool HandleMouseButtonUpEvent(FSlateApplication& SlateApp, const FPointerEvent& MouseEvent) override;

private:
	void Key(const FKey& Pressed, int32 User, bool bDown);

	shipcheck::exporters::seam::Recorder* Recorder;
};

#endif
