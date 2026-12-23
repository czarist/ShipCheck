// ShipCheck test stub: written by ShipCheck from memory of the public Unreal Engine API reference, not checked against it and not from engine source; declarations only (an empty body only where a template needs one).
#pragma once
#include "CoreMinimal.h"
enum class EQueueMode { Mpsc, Spsc };
template <typename ItemType, EQueueMode Mode = EQueueMode::Spsc> class TQueue {
public:
	bool Enqueue(const ItemType& Item);
	bool Enqueue(ItemType&& Item);
	bool Dequeue(ItemType& OutItem);
};
