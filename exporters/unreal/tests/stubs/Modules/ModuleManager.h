// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "Modules/ModuleInterface.h"
class FDefaultModuleImpl : public IModuleInterface {};
class FDefaultGameModuleImpl : public FDefaultModuleImpl {};
#define IMPLEMENT_MODULE(ModuleImplClass, ModuleName) static_assert(sizeof(ModuleImplClass) > 0, #ModuleName);
