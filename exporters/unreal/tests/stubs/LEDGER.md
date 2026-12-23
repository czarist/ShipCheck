# API ledger of the Unreal stubs

One row per symbol the stubs in this folder declare (`docs/exporters.md` 13.3): a type, a member (`Type::member`), an enum value,
a function, a global or a macro. A test (`tests/seam/scan_tests.cpp`) fails when a stubbed symbol has no row, when a row has no
stub, and when the seam source names an Unreal-looking symbol that is in neither table.

**How to read it.** Every row says **"not seen in a real engine"**. The stubs were written by the author from the public Unreal
Engine API reference, **from memory and without network access**: the *Page* column is the name of the API reference entry the
declaration follows, not an address, and no page was opened while this ledger was written (the lane has no network). The *Version*
is the engine the plugin targets (5.9); the *Date* is the day the row was written, not a day a page was read. The *Step* is the
step of `docs/manual-tests.md` section 3 that exercises the symbol in a real engine. Step **U1** compiles the plugin in a 5.9
project and compares every row with the real header: a mismatch is a bug of the stub and of the ledger, fixed with a regression
row; the state of a row becomes `seen on 5.9 on <date>` only when a person ran the step.

Several signatures are known to be uncertain and are marked in the checklist (U1): the parameter type of
`UEnhancedPlayerInput::GetActionValue` (a weak pointer in some versions), the return type of the `FGeometry` position and size
(a deprecation wrapper in some versions), whether `FSlateApplication::RegisterInputPreProcessor` takes a shared pointer, and the
include path of every header the seam names (each stub file has the path of the header the seam includes).

## Stubbed symbols

| Symbol | Page | Version | Date | Step | State |
| --- | --- | --- | --- | --- | --- |
| `APlayerController` | APlayerController | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `APlayerController::GetLocalPlayer` | APlayerController | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `Cast` | Cast | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `CreateWidget` | CreateWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `DEFINE_LOG_CATEGORY_STATIC` | DEFINE_LOG_CATEGORY_STATIC | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `ECVF_Default` | ECVF_Default | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `EConsoleVariableFlags` | EConsoleVariableFlags | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `ENGINE_MAJOR_VERSION` | ENGINE_MAJOR_VERSION | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `ENGINE_MINOR_VERSION` | ENGINE_MINOR_VERSION | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `ENGINE_PATCH_VERSION` | ENGINE_PATCH_VERSION | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `EQueueMode` | EQueueMode | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `EQueueMode::Mpsc` | EQueueMode | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `EQueueMode::Spsc` | EQueueMode | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `ESlateBrushDrawType` | ESlateBrushDrawType | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `ESlateBrushDrawType::Box` | ESlateBrushDrawType | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `ESlateBrushDrawType::Image` | ESlateBrushDrawType | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `ESlateBrushDrawType::NoDrawType` | ESlateBrushDrawType | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `ESlateBrushDrawType::Type` | ESlateBrushDrawType | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `EVisibility` | EVisibility | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `EVisibility::Visible` | EVisibility | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `EWidgetClipping` | EWidgetClipping | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `EWidgetClipping::ClipToBounds` | EWidgetClipping | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `EWidgetClipping::Inherit` | EWidgetClipping | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `FAnalogInputEvent` | FAnalogInputEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FAnalogInputEvent::GetAnalogValue` | FAnalogInputEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FArrangedChildren` | FArrangedChildren | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedChildren::FArrangedChildren` | FArrangedChildren | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedChildren::Num` | FArrangedChildren | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedChildren::operator[]` | FArrangedChildren | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedWidget` | FArrangedWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedWidget::Geometry` | FArrangedWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FArrangedWidget::Widget` | FArrangedWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FColor` | FColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FColor::A` | FColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FColor::B` | FColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FColor::G` | FColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FColor::R` | FColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FCommandLine` | FCommandLine | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FCommandLine::Get` | FCommandLine | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FConsoleCommandWithArgsDelegate` | FConsoleCommandWithArgsDelegate | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `FConsoleCommandWithArgsDelegate::CreateLambda` | FConsoleCommandWithArgsDelegate | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `FCoreDelegates` | FCoreDelegates | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FCoreDelegates::OnEndFrame` | FCoreDelegates | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FCoreUObjectDelegates` | FCoreUObjectDelegates | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `FCoreUObjectDelegates::PostLoadMapWithWorld` | FCoreUObjectDelegates | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `FDateTime` | FDateTime | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FDateTime::ToString` | FDateTime | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FDateTime::UtcNow` | FDateTime | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FDefaultGameModuleImpl` | FDefaultGameModuleImpl | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `FDefaultModuleImpl` | FDefaultModuleImpl | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `FDelegateHandle` | FDelegateHandle | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FGeometry` | FGeometry | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FGeometry::GetAbsolutePosition` | FGeometry | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FGeometry::GetAbsoluteSize` | FGeometry | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FGeometry::MakeRoot` | FGeometry | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FInputActionValue` | FInputActionValue | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `FInputActionValue::Get` | FInputActionValue | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `FKey` | FKey | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKey::GetFName` | FKey | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKey::IsGamepadKey` | FKey | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKeyEvent` | FKeyEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKeyEvent::GetKey` | FKeyEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKeyEvent::GetUserIndex` | FKeyEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FKeyEvent::IsRepeat` | FKeyEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FLinearColor` | FLinearColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FLinearColor::ToFColor` | FLinearColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FMath` | FMath | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FMath::CeilToInt` | FMath | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FMath::FloorToInt` | FMath | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FMath::RoundToInt` | FMath | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FName` | FName | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FName::ToString` | FName | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FOnPostLoadMapWithWorld` | FOnPostLoadMapWithWorld | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `FOnPostLoadMapWithWorld::AddLambda` | FOnPostLoadMapWithWorld | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `FOnPostLoadMapWithWorld::Remove` | FOnPostLoadMapWithWorld | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `FParse` | FParse | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FParse::Param` | FParse | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FParse::Value` | FParse | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FPaths` | FPaths | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FPaths::ConvertRelativePathToFull` | FPaths | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FPaths::ProjectSavedDir` | FPaths | 5.9 | 2026-12-23 | U11 | not seen in a real engine |
| `FPlatformMemory` | FPlatformMemory | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FPlatformMemory::GetStats` | FPlatformMemory | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FPlatformMemoryStats` | FPlatformMemoryStats | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FPlatformMemoryStats::UsedPhysical` | FPlatformMemoryStats | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FPlatformMemoryStats::UsedVirtual` | FPlatformMemoryStats | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FPlatformTime` | FPlatformTime | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FPlatformTime::Cycles64` | FPlatformTime | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FPlatformTime::GetSecondsPerCycle64` | FPlatformTime | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FPointerEvent` | FPointerEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FPointerEvent::GetEffectingButton` | FPointerEvent | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSimpleMulticastDelegate` | FSimpleMulticastDelegate | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FSimpleMulticastDelegate::AddLambda` | FSimpleMulticastDelegate | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FSimpleMulticastDelegate::Remove` | FSimpleMulticastDelegate | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `FSlateApplication` | FSlateApplication | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSlateApplication::Get` | FSlateApplication | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSlateApplication::IsInitialized` | FSlateApplication | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSlateApplication::RegisterInputPreProcessor` | FSlateApplication | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSlateApplication::UnregisterInputPreProcessor` | FSlateApplication | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `FSlateBrush` | FSlateBrush | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateBrush::DrawAs` | FSlateBrush | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateBrush::GetResourceObject` | FSlateBrush | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateColor` | FSlateColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateColor::GetSpecifiedColor` | FSlateColor | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateFontInfo` | FSlateFontInfo | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateFontInfo::Size` | FSlateFontInfo | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `FSlateLayoutTransform` | FSlateLayoutTransform | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FString` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::Contains` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::FString` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::IsEmpty` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::operator*` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::operator+` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FString::operator+=` | FString | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `FSubsystemCollectionBase` | FSubsystemCollectionBase | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `FUObjectArray` | FUObjectArray | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FUObjectArray::GetObjectArrayNum` | FUObjectArray | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `FVector2f` | FVector2f | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FVector2f::FVector2f` | FVector2f | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FVector2f::X` | FVector2f | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FVector2f::Y` | FVector2f | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `FWorldContext` | FWorldContext | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `FWorldContext::World` | FWorldContext | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `GENERATED_BODY` | GENERATED_BODY | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `GEditor` | GEditor | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `GUObjectArray` | GUObjectArray | 5.9 | 2026-12-23 | U6 | not seen in a real engine |
| `GetDefault` | GetDefault | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `IConsoleCommand` | IConsoleCommand | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `IConsoleManager` | IConsoleManager | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `IConsoleManager::Get` | IConsoleManager | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `IConsoleManager::RegisterConsoleCommand` | IConsoleManager | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `IConsoleManager::UnregisterConsoleObject` | IConsoleManager | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `IConsoleObject` | IConsoleObject | 5.9 | 2026-12-23 | U13 | not seen in a real engine |
| `ICursor` | ICursor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::HandleAnalogInputEvent` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::HandleKeyDownEvent` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::HandleKeyUpEvent` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::HandleMouseButtonDownEvent` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::HandleMouseButtonUpEvent` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::Tick` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IInputProcessor::~IInputProcessor` | IInputProcessor | 5.9 | 2026-12-23 | U8 | not seen in a real engine |
| `IMPLEMENT_MODULE` | IMPLEMENT_MODULE | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `IModuleInterface` | IModuleInterface | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `IModuleInterface::ShutdownModule` | IModuleInterface | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `IModuleInterface::StartupModule` | IModuleInterface | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `IModuleInterface::~IModuleInterface` | IModuleInterface | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `INDEX_NONE` | INDEX_NONE | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `IsRunningCommandlet` | IsRunningCommandlet | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `IsRunningDedicatedServer` | IsRunningDedicatedServer | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `LoadClass` | LoadClass | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `MakeShared` | MakeShared | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `MoveTemp` | MoveTemp | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `SWidget` | SWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `SWidget::ArrangeChildren` | SWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `SWidget::SlatePrepass` | SWidget | 5.9 | 2026-12-23 | U15 | not seen in a real engine |
| `TArray` | TArray | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TArray::Num` | TArray | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TArray::begin` | TArray | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TArray::end` | TArray | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TCHAR` | TCHAR | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TCHAR_TO_UTF8` | TCHAR_TO_UTF8 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TEXT` | TEXT | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TMap` | TMap | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TMap::Find` | TMap | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TObjectPtr` | TObjectPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TObjectPtr::Get` | TObjectPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TObjectPtr::operator T*` | TObjectPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TObjectPtr::operator->` | TObjectPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TQueue` | TQueue | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `TQueue::Dequeue` | TQueue | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `TQueue::Enqueue` | TQueue | 5.9 | 2026-12-23 | U5 | not seen in a real engine |
| `TSharedPtr` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedPtr::Get` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedPtr::IsValid` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedPtr::Reset` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedPtr::TSharedPtr` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedPtr::operator->` | TSharedPtr | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedRef` | TSharedRef | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedRef::Get` | TSharedRef | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `TSharedRef::operator->` | TSharedRef | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UBlueprintFunctionLibrary` | UBlueprintFunctionLibrary | 5.9 | 2026-12-23 | U10 | not seen in a real engine |
| `UBorder` | UBorder | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UBorder::Background` | UBorder | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UBorder::BrushColor` | UBorder | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UCLASS` | UCLASS | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `UClass` | UClass | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UClass::GetSuperClass` | UClass | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UCommandlet` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UCommandlet::IsClient` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UCommandlet::IsEditor` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UCommandlet::IsServer` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UCommandlet::LogToConsole` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UCommandlet::Main` | UCommandlet | 5.9 | 2026-12-23 | U12 | not seen in a real engine |
| `UDeveloperSettings` | UDeveloperSettings | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `UE_LOG` | UE_LOG | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `UEditorEngine` | UEditorEngine | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UEditorEngine::GetEditorWorldContext` | UEditorEngine | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UEnhancedInputLocalPlayerSubsystem` | UEnhancedInputLocalPlayerSubsystem | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UEnhancedInputLocalPlayerSubsystem::GetPlayerInput` | UEnhancedInputLocalPlayerSubsystem | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UEnhancedPlayerInput` | UEnhancedPlayerInput | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UEnhancedPlayerInput::GetActionValue` | UEnhancedPlayerInput | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UFUNCTION` | UFUNCTION | 5.9 | 2026-12-23 | U10 | not seen in a real engine |
| `UGameInstance` | UGameInstance | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UGameInstance::GetFirstLocalPlayerController` | UGameInstance | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UGameInstanceSubsystem` | UGameInstanceSubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `UGameInstanceSubsystem::GetGameInstance` | UGameInstanceSubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `UImage` | UImage | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UImage::Brush` | UImage | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UImage::ColorAndOpacity` | UImage | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UInputAction` | UInputAction | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `ULocalPlayer` | ULocalPlayer | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `ULocalPlayer::GetSubsystem` | ULocalPlayer | 5.9 | 2026-12-23 | U9 | not seen in a real engine |
| `UObject` | UObject | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UObject::GetClass` | UObject | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UObject::GetName` | UObject | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UObject::GetOutermost` | UObject | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UPROPERTY` | UPROPERTY | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `UPackage` | UPackage | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `UPanelWidget` | UPanelWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UPanelWidget::GetChildAt` | UPanelWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UPanelWidget::GetChildrenCount` | UPanelWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `USubsystem` | USubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `USubsystem::Deinitialize` | USubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `USubsystem::Initialize` | USubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `USubsystem::ShouldCreateSubsystem` | USubsystem | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `UTF8_TO_TCHAR` | UTF8_TO_TCHAR | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `UTextBlock` | UTextBlock | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UTextBlock::GetColorAndOpacity` | UTextBlock | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UTextBlock::GetFont` | UTextBlock | 5.9 | 2026-12-23 | U16 | not seen in a real engine |
| `UUserWidget` | UUserWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UUserWidget::TakeWidget` | UUserWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UUserWidget::WidgetTree` | UUserWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget::GetCachedWidget` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget::GetClipping` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget::GetIsEnabled` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget::GetRenderOpacity` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidget::IsVisible` | UWidget | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidgetTree` | UWidgetTree | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWidgetTree::RootWidget` | UWidgetTree | 5.9 | 2026-12-23 | U14 | not seen in a real engine |
| `UWorld` | UWorld | 5.9 | 2026-12-23 | U7 | not seen in a real engine |
| `int32` | int32 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `int64` | int64 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `uint32` | uint32 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `uint64` | uint64 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |
| `uint8` | uint8 | 5.9 | 2026-12-23 | U1 | not seen in a real engine |

## Names that are not stubbed

Names the seam uses that the build or the header tool supplies, so no stub declares them: the build defines of Unreal's build tool
(the compile check defines them itself, `tools/run-tests.sh`), the specifiers of the reflection macros (the stubs' macros swallow
them; only Unreal's header tool reads them) and the verbosity tokens of the log macros.

| Symbol | Page | Version | Date | Step | State |
| --- | --- | --- | --- | --- | --- |
| `UE_BUILD_DEBUG` | Build configurations | 5.9 | 2026-12-23 | U18 | not seen in a real engine |
| `UE_BUILD_DEVELOPMENT` | Build configurations | 5.9 | 2026-12-23 | U18 | not seen in a real engine |
| `UE_BUILD_TEST` | Build configurations | 5.9 | 2026-12-23 | U18 | not seen in a real engine |
| `UE_BUILD_SHIPPING` | Build configurations | 5.9 | 2026-12-23 | U18 | not seen in a real engine |
| `WITH_EDITOR` | Build configurations | 5.9 | 2026-12-23 | U2 | not seen in a real engine |
| `Config` | UCLASS and UPROPERTY specifiers | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `DefaultConfig` | UCLASS specifiers | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `EditAnywhere` | UPROPERTY specifiers | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `Category` | UPROPERTY and UFUNCTION specifiers | 5.9 | 2026-12-23 | U3 | not seen in a real engine |
| `BlueprintCallable` | UFUNCTION specifiers | 5.9 | 2026-12-23 | U10 | not seen in a real engine |
| `BlueprintPure` | UFUNCTION specifiers | 5.9 | 2026-12-23 | U10 | not seen in a real engine |
| `Display` | Logging, verbosity | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `Log` | Logging, verbosity | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
| `All` | Logging, verbosity | 5.9 | 2026-12-23 | U4 | not seen in a real engine |
