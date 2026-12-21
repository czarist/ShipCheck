using UnityEngine;

namespace ShipCheck.Exporters.Runtime
{
    /// <summary>
    /// The one object that gives the capture its frames (docs/exporters.md 4.3): `Update` hands the engine's own frame
    /// time to the recorder, and quitting finishes the files, so a normal quit never leaves a spool behind. Created by
    /// <see cref="Bootstrap"/>; the game does not add it.
    /// </summary>
    internal sealed class ShipCheckDriver : MonoBehaviour
    {
        internal RecorderBackend Backend;

        private void Update()
        {
            if (Backend != null) Backend.Tick(Time.unscaledDeltaTime);
        }

        private void OnApplicationQuit()
        {
            if (Backend != null) Backend.Stop();
        }
    }
}
