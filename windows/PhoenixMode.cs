using System;

namespace VictronSchalter
{
    internal enum PhoenixMode { Unknown, On = 2, Off = 4, Eco = 5 }

    // Bluetooth-Pakete für das Modusregister 0x0200 aus PhoenixMode.java.
    internal sealed class PhoenixReplies
    {
        internal const string ReadCommand = "050381190200";

        private byte[] pending = new byte[0];

        internal static string WriteCommand(PhoenixMode mode)
        {
            switch (mode)
            {
                case PhoenixMode.On: return "0603821902004102";
                case PhoenixMode.Off: return "0603821902004104";
                default: throw new ArgumentOutOfRangeException("mode");
            }
        }

        private static PhoenixMode Decode(byte value)
        {
            if (value == 3) return PhoenixMode.On;
            if (value == 2 || value == 4 || value == 5) return (PhoenixMode)value;
            return PhoenixMode.Unknown;
        }

        internal static PhoenixMode ReadControl(byte[] packet)
        {
            if (packet.Length < 7 || packet[0] != 8 || packet[1] != 3 || packet[2] != 0x19
                || packet[3] != 2 || packet[4] != 0 || packet[5] != 0x41)
                return PhoenixMode.Unknown;

            return Decode(packet[6]);
        }

        // 0004 führt die Antwort fort. Mit 0003 endet sie.
        internal PhoenixMode Append(byte[] packet, bool lastChunk)
        {
            byte[] data = new byte[pending.Length + packet.Length];
            pending.CopyTo(data, 0);
            packet.CopyTo(data, pending.Length);
            PhoenixMode mode = PhoenixMode.Unknown;
            int offset = 0;

            while (offset < data.Length)
            {
                int available = data.Length - offset;
                int kind = data[offset];
                if (kind != 8 && kind != 9)
                {
                    offset++;
                    continue;
                }

                if (available < 3) break;
                int addressType = data[offset + 2];
                if (addressType != 0x18 && addressType != 0x19 && kind == 8)
                {
                    offset++;
                    continue;
                }

                int header = addressType == 0x19 ? 5 : addressType == 0x18 ? 4 : 3;
                if (available <= header) break;
                if (kind == 9)
                {
                    offset += header + 1;
                    continue;
                }

                // Fremde Register mitsamt ihrem Nutzwert überspringen.
                int marker = data[offset + header];
                int lengthBytes = 1;
                int payload;
                if (marker >= 0x40 && marker <= 0x57)
                {
                    payload = marker - 0x40;
                }
                else if (marker == 0x58)
                {
                    if (available <= header + 1) break;
                    lengthBytes = 2;
                    payload = data[offset + header + 1];
                }
                else
                {
                    offset++;
                    continue;
                }

                int length = header + lengthBytes + payload;
                if (available < length) break;
                if (addressType == 0x19 && data[offset + 1] == 3 && data[offset + 3] == 2
                    && data[offset + 4] == 0 && payload == 1)
                    mode = Decode(data[offset + header + lengthBytes]);

                offset += length;
            }

            pending = new byte[lastChunk ? 0 : data.Length - offset];
            Array.Copy(data, offset, pending, 0, pending.Length);
            return mode;
        }
    }
}
