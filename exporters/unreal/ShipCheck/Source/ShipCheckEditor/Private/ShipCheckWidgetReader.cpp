#include "ShipCheckWidgetReader.h"
#include "Components/Widget.h"
#include "Engine/World.h"
#include "Styling/SlateBrush.h"
#include "Layout/Geometry.h"
#include "UObject/UObjectGlobals.h"
#include "UObject/Class.h"
#include "UObject/Casts.h"
#include "Math/Color.h"
#include "Math/UnrealMathUtility.h"

#include <map>

#include "Blueprint/UserWidget.h"
#include "Blueprint/WidgetTree.h"
#include "Components/Border.h"
#include "Components/Image.h"
#include "Components/PanelWidget.h"
#include "Components/TextBlock.h"
#include "Core/Capture/Session.h"
#include "Core/Ui/Colour.h"
#include "Editor.h"
#include "Layout/ArrangedChildren.h"
#include "ShipCheckSettings.h"
#include "Widgets/SWidget.h"

namespace
{
	using shipcheck::exporters::Colour;
	using shipcheck::exporters::Conf;
	using shipcheck::exporters::Layer;
	using shipcheck::exporters::Model;
	using shipcheck::exporters::Node;
	using shipcheck::exporters::Rgba;
	using shipcheck::exporters::TextInfo;
	using shipcheck::exporters::Value;

	using FBoxes = std::map<const SWidget*, FGeometry>;

	struct FContext
	{
		const UShipCheckSettings* Settings;
		const FBoxes* Boxes;
		std::vector<Value>* Problems;
	};

	std::string Utf8(const FString& Text)
	{
		return std::string(TCHAR_TO_UTF8(*Text));
	}

	// Every widget Slate arranges below `Widget`, with its geometry in the viewport.
	void Arrange(const TSharedRef<SWidget>& Widget, const FGeometry& Geometry, FBoxes& Boxes)
	{
		FArrangedChildren Children(EVisibility::Visible);
		Widget->ArrangeChildren(Geometry, Children);
		for (int32 Index = 0; Index < Children.Num(); ++Index)
		{
			const FArrangedWidget& Child = Children[Index];
			Boxes.emplace(&Child.Widget.Get(), Child.Geometry);
			Arrange(Child.Widget, Child.Geometry, Boxes);
		}
	}

	Rgba Packed(const FLinearColor& Linear)
	{
		const FColor Colour8 = Linear.ToFColor(true);
		return {Colour8.R, Colour8.G, Colour8.B, Colour8.A};
	}

	// What a brush draws behind its widget: nothing, one flat colour, or something the exporter cannot know (a texture or a material).
	Layer Behind(const FSlateBrush& Brush, const FLinearColor& Tint)
	{
		Layer layer;
		if (Brush.DrawAs == ESlateBrushDrawType::NoDrawType)
		{
			return layer;
		}
		layer.state = Brush.GetResourceObject() != nullptr ? Layer::Unknown : Layer::Flat;
		layer.rgba = Packed(Tint);
		return layer;
	}

	void Visit(UWidget* Widget, int Parent, const std::string& Prefix, const Rgba& ParentTint, const FContext& Context, std::vector<Node>& Out)
	{
		Node Item;
		Item.path = Prefix + Utf8(Widget->GetName());
		for (const UClass* Class = Widget->GetClass(); Class != nullptr; Class = Class->GetSuperClass())
		{
			Item.classes.push_back(Utf8(Class->GetName()));
		}
		Item.parent = Parent;
		Item.visible = Widget->IsVisible();
		Item.disabled = !Widget->GetIsEnabled();
		Item.clips = Widget->GetClipping() != EWidgetClipping::Inherit;
		const int Opacity = FMath::RoundToInt(Widget->GetRenderOpacity() * 255.0f);
		Item.selfTint = {255, 255, 255, Opacity < 0 ? 0 : (Opacity > 255 ? 255 : Opacity)};
		Item.tint = Colour::Tint(ParentTint, Item.selfTint);

		const TSharedPtr<SWidget> Slate = Widget->GetCachedWidget();
		const auto Found = Slate.IsValid() ? Context.Boxes->find(Slate.Get()) : Context.Boxes->end();
		if (Found != Context.Boxes->end())
		{
			const FVector2f Position = Found->second.GetAbsolutePosition();
			const FVector2f Size = Found->second.GetAbsoluteSize();
			const int Left = FMath::FloorToInt(Position.X);
			const int Top = FMath::FloorToInt(Position.Y);
			Item.box = {Left, Top, FMath::CeilToInt(Position.X + Size.X) - Left, FMath::CeilToInt(Position.Y + Size.Y) - Top};
		}
		if (const UTextBlock* Text = Cast<UTextBlock>(Widget))
		{
			TextInfo Info;
			Info.fg = Packed(Text->GetColorAndOpacity().GetSpecifiedColor());
			Info.size = FMath::RoundToInt(Text->GetFont().Size);
			Item.text = Info;
		}
		else if (const UBorder* Border = Cast<UBorder>(Widget))
		{
			Item.layer = Behind(Border->Background, Border->BrushColor);
		}
		else if (const UImage* Picture = Cast<UImage>(Widget))
		{
			Item.layer = Behind(Picture->Brush, Picture->ColorAndOpacity);
		}
		if (const FString* Marks = Context.Settings->Marks.Find(FString(UTF8_TO_TCHAR(Item.path.c_str()))))
		{
			const Model::Parsed Parsed = Model::FromJson(Utf8(*Marks));
			if (Parsed.ok && Parsed.value.IsObject())
			{
				Item.marks = Parsed.value;
			}
			else
			{
				Context.Problems->push_back(Conf::Invalid("Marks"));
			}
		}
		const int Index = static_cast<int>(Out.size());
		const Rgba OwnTint = Item.tint;
		Out.push_back(std::move(Item));
		if (const UPanelWidget* Panel = Cast<UPanelWidget>(Widget))
		{
			for (int32 Child = 0; Child < Panel->GetChildrenCount(); ++Child)
			{
				Visit(Panel->GetChildAt(Child), Index, Prefix + Utf8(Widget->GetName()) + "/", OwnTint, Context, Out);
			}
		}
	}
}

FShipCheckWidgetReader::FShipCheckWidgetReader(const UShipCheckSettings* InSettings) : Settings(InSettings)
{
}

bool FShipCheckWidgetReader::Read(const std::string& Scene, int Width, int Height, int Frames, std::vector<Node>& Nodes, std::vector<Node>& Next,
								  std::vector<Value>& Problems)
{
	UClass* Class = LoadClass<UUserWidget>(nullptr, UTF8_TO_TCHAR(Scene.c_str()));
	UWorld* World = GEditor != nullptr ? GEditor->GetEditorWorldContext().World() : nullptr;
	UUserWidget* Widget = (Class != nullptr && World != nullptr) ? CreateWidget<UUserWidget>(World, Class) : nullptr;
	if (Widget == nullptr || Widget->WidgetTree == nullptr || Widget->WidgetTree->RootWidget == nullptr)
	{
		Problems.push_back(Conf::Problem("exporter.resource_unreadable", {{"path", Value::String(Scene)}}));
		return false;
	}
	const TSharedRef<SWidget> Slate = Widget->TakeWidget();
	const FGeometry Root = FGeometry::MakeRoot(FVector2f(static_cast<float>(Width), static_cast<float>(Height)), FSlateLayoutTransform());
	auto Snapshot = [&](std::vector<Node>& Out)
	{
		Slate->SlatePrepass(1.0f);
		FBoxes Boxes;
		Boxes.emplace(&Slate.Get(), Root);
		Arrange(Slate, Root, Boxes);
		const FContext Context{Settings, &Boxes, &Problems};
		Out.clear();
		Visit(Widget->WidgetTree->RootWidget, -1, "", Rgba{255, 255, 255, 255}, Context, Out);
	};
	Snapshot(Nodes);
	if (Frames > 0)
	{
		for (int Pass = 1; Pass < Frames; ++Pass)
		{
			Slate->SlatePrepass(1.0f);
		}
		Snapshot(Next);
	}
	return Problems.empty();
}
