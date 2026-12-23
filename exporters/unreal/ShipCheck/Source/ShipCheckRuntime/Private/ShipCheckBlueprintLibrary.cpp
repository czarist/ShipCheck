#include "ShipCheckBlueprintLibrary.h"

#include "Plain/Gate.h"

#if SHIPCHECK_CAPTURE
#include "ShipCheckBus.h"

namespace
{
	using shipcheck::exporters::seam::Call;

	void Send(Call::Kind Kind, const FString& A, const FString& B, int64 Value, double Real, int32 Direction)
	{
		Call Item;
		Item.kind = Kind;
		Item.a = std::string(TCHAR_TO_UTF8(*A));
		Item.b = std::string(TCHAR_TO_UTF8(*B));
		Item.t = ShipCheckBus::NowMicros();
		Item.value = Value;
		Item.real = Real;
		Item.direction = static_cast<int>(Direction);
		ShipCheckBus::Post(std::move(Item));
	}
}
#endif

void UShipCheckBlueprintLibrary::StartSession(const FString& OptionsJson)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Start, OptionsJson, FString(), 0, 0.0, 0);
#else
	(void)OptionsJson;
#endif
}

void UShipCheckBlueprintLibrary::StopSession()
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Stop, FString(), FString(), 0, 0.0, 0);
#endif
}

void UShipCheckBlueprintLibrary::Cue(const FString& Id, int32 Direction)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Cue, Id, FString(), 0, 0.0, Direction);
#else
	(void)Id;
	(void)Direction;
#endif
}

void UShipCheckBlueprintLibrary::Visual(const FString& Id, int32 Direction)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Visual, Id, FString(), 0, 0.0, Direction);
#else
	(void)Id;
	(void)Direction;
#endif
}

void UShipCheckBlueprintLibrary::Counter(const FString& Id, int64 Value)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Counter, Id, FString(), Value, 0.0, 0);
#else
	(void)Id;
	(void)Value;
#endif
}

void UShipCheckBlueprintLibrary::InputValue(const FString& Device, const FString& Control, double Value)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Input, Device, Control, 0, Value, 0);
#else
	(void)Device;
	(void)Control;
	(void)Value;
#endif
}

void UShipCheckBlueprintLibrary::RecordApplied(const FString& Device, const FString& Control, double Value)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Applied, Device, Control, 0, Value, 0);
#else
	(void)Device;
	(void)Control;
	(void)Value;
#endif
}

void UShipCheckBlueprintLibrary::MarkScene(const FString& MapPath)
{
#if SHIPCHECK_CAPTURE
	Send(Call::Kind::Scene, MapPath, FString(), 0, 0.0, 0);
#else
	(void)MapPath;
#endif
}

bool UShipCheckBlueprintLibrary::IsCaptureCompiledIn()
{
	return SHIPCHECK_CAPTURE != 0;
}
