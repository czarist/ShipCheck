#include "ShipCheckBus.h"
#include "HAL/PlatformTime.h"

#if SHIPCHECK_CAPTURE

#include <atomic>

#include "Core/Capture/Conversion.h"

namespace ShipCheckBus
{
	namespace
	{
		std::atomic<bool> bOpen{false};
		std::atomic<uint64> StartCycles{0};
	}

	FCalls& Calls()
	{
		static FCalls Queue;
		return Queue;
	}

	bool IsOpen() { return bOpen.load(); }

	void Open()
	{
		Calls().Clear();
		StartCycles.store(FPlatformTime::Cycles64());
		bOpen.store(true);
	}

	void Close()
	{
		bOpen.store(false);
		Calls().Clear();
	}

	int64 NowMicros()
	{
		const uint64 Elapsed = FPlatformTime::Cycles64() - StartCycles.load();
		return shipcheck::exporters::Conversion::Usec(static_cast<double>(Elapsed) * FPlatformTime::GetSecondsPerCycle64());
	}

	void Post(shipcheck::exporters::seam::Call Item)
	{
		if (IsOpen())
		{
			Calls().Push(std::move(Item));
		}
	}
}

#endif
