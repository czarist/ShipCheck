#include "Modules/ModuleManager.h"

// ShipCheckCore is a module only so that Unreal compiles the engine-free core (Private/Core and Public/Core). This is the only
// file of the module that includes an engine header.
IMPLEMENT_MODULE(FDefaultModuleImpl, ShipCheckCore)
