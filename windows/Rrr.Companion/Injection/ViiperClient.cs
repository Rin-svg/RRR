using System.Net.Sockets;
using Rrr.Companion.Protocol;
using System.Text;
using System.Text.Json;

namespace Rrr.Companion.Injection;

/// <summary>
/// Client minimal de l'API TCP locale VIIPER. Les requêtes sont terminées par un octet nul et les réponses sont lues jusqu'à la fermeture.
/// </summary>
public sealed class ViiperClient : IDisposable
{
    private const string Host = "127.0.0.1";
    private const int Port = 3242;

    public string Api(string request)
    {
        using TcpClient client = new();
        client.Connect(Host, Port);
        using NetworkStream stream = client.GetStream();
        byte[] payload = Encoding.UTF8.GetBytes(request + "\0");
        stream.Write(payload, 0, payload.Length);

        using MemoryStream response = new();
        byte[] buffer = new byte[4096];
        while (true)
        {
            int read = stream.Read(buffer, 0, buffer.Length);
            if (read <= 0)
            {
                break;
            }

            response.Write(buffer, 0, read);
        }

        return Encoding.UTF8.GetString(response.ToArray());
    }

    public (int BusId, string DeviceId) CreateDevice(DeviceKind device, string? typeOverride = null)
    {
        JsonElement busList = JsonDocument.Parse(Api("bus/list")).RootElement;
        int busId;
        if (busList.TryGetProperty("buses", out JsonElement buses) && buses.GetArrayLength() > 0)
        {
            busId = buses[0].GetInt32();
        }
        else
        {
            JsonElement created = JsonDocument.Parse(Api("bus/create")).RootElement;
            busId = created.GetProperty("busId").GetInt32();
        }

        string type = typeOverride ?? ViiperPacketBuilder.DeviceType(device);
        string response = Api($"bus/{busId}/add {{\"type\":\"{type}\"}}");
        JsonElement deviceJson = JsonDocument.Parse(response).RootElement;
        string deviceId = deviceJson.GetProperty("devId").GetString()
            ?? throw new RrrProtocolException("VIIPER did not return a device id");
        return (busId, deviceId);
    }

    public NetworkStream OpenStream(int busId, string deviceId)
    {
        TcpClient client = new();
        client.Connect(Host, Port);
        NetworkStream stream = client.GetStream();
        byte[] payload = Encoding.UTF8.GetBytes($"bus/{busId}/{deviceId}\0");
        stream.Write(payload, 0, payload.Length);
        return stream;
    }

    public void RemoveDevice(int busId, string deviceId)
    {
        try
        {
            _ = Api($"bus/{busId}/remove {deviceId}");
        }
        catch
        {
            // Best effort cleanup.
        }
    }

    public void Dispose()
    {
    }
}
