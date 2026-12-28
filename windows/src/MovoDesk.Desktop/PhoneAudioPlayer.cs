using NAudio.Wave;

namespace MovoDesk.Desktop;

public sealed class PhoneAudioPlayer : IDisposable
{
    public sealed record OutputDeviceInfo(int DeviceNumber, string Name, bool IsVbCable);

    private readonly WaveFormat _format = new(16000, 16, 1);
    private BufferedWaveProvider? _buffer;
    private WaveOutEvent? _output;
    private int _selectedDevice = -1;
    private readonly object _lock = new();

    public bool Muted { get; set; }
    public double Gain { get; set; } = 1.0;
    public event Action<double>? LevelChanged;

    public List<OutputDeviceInfo> GetOutputDevices()
    {
        var list = new List<OutputDeviceInfo>();
        for (int i = 0; i < WaveOut.DeviceCount; i++)
        {
            var caps = WaveOut.GetCapabilities(i);
            bool isVb = caps.ProductName.Contains("CABLE Input", StringComparison.OrdinalIgnoreCase)
                        || caps.ProductName.Contains("VB-Audio", StringComparison.OrdinalIgnoreCase);
            list.Add(new OutputDeviceInfo(i, caps.ProductName, isVb));
        }
        return list;
    }

    public bool HasVbCable() => GetOutputDevices().Any(d => d.IsVbCable);

    public void SelectDevice(int deviceNumber)
    {
        lock (_lock)
        {
            if (_selectedDevice == deviceNumber && _output is not null) return;
            _selectedDevice = deviceNumber;
            StopInternal();
            try
            {
                _buffer = new BufferedWaveProvider(_format)
                {
                    DiscardOnBufferOverflow = true,
                    BufferDuration = TimeSpan.FromMilliseconds(350)
                };
                _output = new WaveOutEvent
                {
                    DeviceNumber = deviceNumber,
                    DesiredLatency = 80
                };
                _output.Init(_buffer);
                _output.Play();
            }
            catch
            {
                StopInternal();
            }
        }
    }

    public void WritePcm(byte[] pcmBytes)
    {
        if (pcmBytes.Length < 2) return;

        double gain = Math.Clamp(Gain, 0.0, 3.0);
        byte[] outBuf = Math.Abs(gain - 1.0) < 0.01 ? pcmBytes : new byte[pcmBytes.Length];

        // Compute RMS mic level (0..100) and apply gain multiplier
        double sumSq = 0;
        int samples = pcmBytes.Length / 2;
        for (int i = 0; i < pcmBytes.Length - 1; i += 2)
        {
            short raw = (short)(pcmBytes[i] | (pcmBytes[i + 1] << 8));
            int scaled = (int)Math.Clamp(raw * gain, short.MinValue, short.MaxValue);
            if (!ReferenceEquals(outBuf, pcmBytes))
            {
                outBuf[i] = (byte)(scaled & 0xFF);
                outBuf[i + 1] = (byte)((scaled >> 8) & 0xFF);
            }
            double norm = scaled / 32768.0;
            sumSq += norm * norm;
        }
        double rms = Math.Sqrt(sumSq / Math.Max(1, samples));
        double level = Muted ? 0 : Math.Clamp(rms * 280.0, 0, 100);
        LevelChanged?.Invoke(level);

        if (Muted) return;
        lock (_lock)
        {
            if (_output is null && _selectedDevice >= 0)
            {
                SelectDevice(_selectedDevice);
            }
            _buffer?.AddSamples(outBuf, 0, outBuf.Length);
        }
    }

    private void StopInternal()
    {
        try { _output?.Stop(); } catch { }
        try { _output?.Dispose(); } catch { }
        _output = null;
        _buffer = null;
    }

    public void Dispose()
    {
        lock (_lock) StopInternal();
    }
}
