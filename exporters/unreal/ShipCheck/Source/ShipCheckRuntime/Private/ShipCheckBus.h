#pragma once

#include "Plain/Gate.h"
#if SHIPCHECK_CAPTURE

#include "Containers/Queue.h"
#include "CoreMinimal.h"
#include "Plain/CallQueue.h"

// The bounded queue of the calls a game makes from any thread, and the session clock they are stamped with (docs/exporters.md
// 13.7). Any thread pushes; the game thread drains it once a frame. Nothing here reads a wall clock.
namespace ShipCheckBus
{
	// The storage of the call queue: Unreal's lock-free queue, one consumer.
	struct FStorage
	{
		TQueue<shipcheck::exporters::seam::Call, EQueueMode::Mpsc> Queue;

		bool Enqueue(shipcheck::exporters::seam::Call Item) { return Queue.Enqueue(MoveTemp(Item)); }
		bool Dequeue(shipcheck::exporters::seam::Call& Item) { return Queue.Dequeue(Item); }
	};

	using FCalls = shipcheck::exporters::seam::CallQueue<FStorage>;

	FCalls& Calls();

	// The queue takes calls only while a subsystem runs; a call with nobody to read it is dropped silently.
	bool IsOpen();
	void Open();
	void Close();

	// The session clock in microseconds since the subsystem started: ticks of FPlatformTime, one rounding. Any thread.
	int64 NowMicros();

	void Post(shipcheck::exporters::seam::Call Item);
}

#endif
