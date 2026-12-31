package suite.runner;

import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.ByteArrayInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import java.util.concurrent.TimeUnit;

/**
 * mc-testkit 的原生动作还没有告示牌回复和容器点击。只在自建的无压缩测试服和
 * mcbot 之间补齐这两个交互。实际包由客户端侧观察，业务结果仍以插件回调为准。
 */
final class ClientPackets implements AutoCloseable {
    // 顺序为登录、窗口内容、单槽位、粒子、开窗、开牌、记分板、队伍、标题、点击、关窗、牌子回复和绿宝石。
    record Layout(int login, int items, int slot, int particles, int window, int edit,
                  int board, int team, int title, int click, int close, int sign, int emerald) {
        static Layout of(int protocol) {
            return switch (protocol) {
                case 763 -> new Layout(0x28, 0x12, 0x14, 0x26, 0x30, 0x31, 0x58, 0x5a, 0x5f, 0x0b, 0x0c, 0x2e, 765);
                case 767 -> new Layout(0x2b, 0x13, 0x15, 0x29, 0x33, 0x34, 0x5e, 0x60, 0x65, 0x0e, 0x0f, 0x35, 806);
                default -> throw new IllegalArgumentException("无对应的菜单与告示牌协议");
            };
        }
    }

    private final ServerSocket listener = new ServerSocket();
    private final Socket server = new Socket();
    private volatile Socket bot;
    private volatile IOException failure;
    private final Layout layout;
    private final Properties observed = new Properties();
    private boolean playing;
    private String scoreboard;
    private int window = -1;
    private volatile Menu menu;
    private volatile Sign sign;

    private record Sign(long position, boolean front) {}
    private record Menu(int id, int state) {}

    ClientPackets(int port, int protocol) throws IOException {
        layout = Layout.of(protocol);
        listener.bind(new InetSocketAddress(SharedDriver.LOCAL, 0), 1);
        start("共享窗口回执", () -> {
            bot = listener.accept();
            server.connect(new InetSocketAddress(SharedDriver.LOCAL, port), 3000);
            start("共享玩家上行", () -> pump(bot, server, false));
            pump(server, bot, true);
        });
    }

    String address() {
        return SharedDriver.LOCAL + ":" + listener.getLocalPort();
    }

    @FunctionalInterface
    private interface Job { void run() throws IOException; }

    private void start(String name, Job job) {
        Thread thread = new Thread(() -> {
            try {
                job.run();
            } catch (IOException e) {
                failure = e;
                try {
                    close();
                } catch (IOException ignored) { }
            }
        }, name);
        thread.setDaemon(true);
        thread.start();
    }

    private void pump(Socket source, Socket dest, boolean clientBound) throws IOException {
        InputStream in = source.getInputStream();
        while (true) {
            int size = readVarInt(in);
            if (size < 1 || size > 0x1fffff) throw new IOException("无效的游戏包长度");
            byte[] packet = in.readNBytes(size);
            if (packet.length != size) throw new EOFException();
            send(dest, packet);
            if (clientBound) observe(packet);
        }
    }

    private static void send(Socket socket, byte[] data) throws IOException {
        synchronized (socket) {
            var out = socket.getOutputStream();
            writeVarInt(out, data.length);
            out.write(data);
            out.flush();
        }
    }

    private void observe(byte[] packet) throws IOException {
        DataInputStream input = new DataInputStream(new ByteArrayInputStream(packet));
        int id = readVarInt(input);
        if (!playing) {
            playing = id == layout.login;
            return;
        }
        if (id == layout.edit) {
            sign = new Sign(input.readLong(), input.readBoolean());
        } else if (id == layout.window) {
            window = readVarInt(input);
        } else if ((id == layout.items || id == layout.slot) && input.readUnsignedByte() == window) {
            int state = readVarInt(input);
            // 测试菜单前四个槽位为空，第五个为绿宝石。仅在服务端实际同步物品后点击。
            if (id == layout.items) {
                if (readVarInt(input) < 5) return;
                for (int i = 0; i < 4; i++) if (input.readUnsignedByte() != 0) return;
            } else if (input.readShort() != 4) return;
            if (input.readUnsignedByte() != 0 && readVarInt(input) == layout.emerald) {
                menu = new Menu(window, state);
            }
        } else if (id == layout.particles) {
            observed.setProperty("particle", "PASS");
        } else if (id == layout.board) {
            int size = readVarInt(input);
            if (size < 0 || size >= input.available()) throw new IOException("记分板名称无效");
            String key = new String(input.readNBytes(size), StandardCharsets.UTF_8);
            int action = input.readUnsignedByte();
            if (action == 1 && key.equals(scoreboard)) observed.setProperty("removed", "PASS");
            if ((action == 0 || action == 2) && contains(packet, "UPDATED")) {
                scoreboard = key;
                observed.setProperty("scoreboard", "PASS");
            }
        } else if (id == layout.team && contains(packet, "E2E")) {
            observed.setProperty("team", "PASS");
        } else if (id == layout.title && contains(packet, "E2E_TITLE")) {
            observed.setProperty("title", "PASS");
        }
    }

    private static boolean contains(byte[] packet, String text) {
        // 两个协议分别使用 JSON 和网络 NBT 文本组件，测试使用固定 ASCII 标记。
        return new String(packet, StandardCharsets.ISO_8859_1).contains(text);
    }

    void interact(Evidence evidence, boolean returning, long deadline) throws Exception {
        long end = Math.min(deadline, System.nanoTime() + TimeUnit.SECONDS.toNanos(150));
        while (System.nanoTime() < end) {
            if (failure != null) throw new IOException("mcbot 测试连接中断", failure);
            Sign pending = sign;
            if (pending != null && !observed.containsKey("sign")) {
                Thread.sleep(100);
                send(server, encode(layout.sign, out -> {
                    out.writeLong(pending.position);
                    out.writeBoolean(pending.front);
                    out.writeByte(3);
                    out.writeBytes("E2E");
                    out.write(new byte[3]);
                }));
                observed.setProperty("sign", "PASS");
            }
            Menu target = menu;
            boolean allowed = returning || !evidence.live() || evidence.exists("SharedAlpha-peerDisabled");
            if (target != null && allowed && !observed.containsKey("menu")) {
                send(server, encode(layout.click, out -> {
                    out.writeByte(target.id);
                    writeVarInt(out, target.state);
                    out.writeShort(4);
                    // 左键、普通点击、无本地改动、空光标。服务端回调检查物品和所属窗口。
                    out.write(new byte[4]);
                }));
                Thread.sleep(300);
                send(server, encode(layout.close, out -> out.writeByte(target.id)));
                observed.setProperty("menu", "PASS");
            }
            if (returning ? evidence.exists("SharedAlpha-rejoin")
                    : evidence.exists("SharedAlpha-join") && evidence.exists("SharedBeta-join")) return;
            Thread.sleep(50);
        }
        throw new IllegalStateException("等待菜单或告示牌交互超时");
    }

    Properties receipts() {
        return (Properties) observed.clone();
    }

    @FunctionalInterface
    private interface Fields { void write(DataOutputStream out) throws IOException; }

    private static byte[] encode(int id, Fields fields) throws IOException {
        var bytes = new ByteArrayOutputStream();
        writeVarInt(bytes, id);
        fields.write(new DataOutputStream(bytes));
        return bytes.toByteArray();
    }

    private static int readVarInt(InputStream in) throws IOException {
        int value = 0;
        for (int shift = 0; shift < 35; shift += 7) {
            int segment = in.read();
            if (segment < 0) throw new EOFException();
            value |= (segment & 127) << shift;
            if (segment < 128) return value;
        }
        throw new IOException("无效的游戏协议数值");
    }

    private static void writeVarInt(OutputStream out, int value) throws IOException {
        while ((value & ~127) != 0) {
            out.write((value & 127) | 128);
            value >>>= 7;
        }
        out.write(value);
    }

    @Override
    public void close() throws IOException {
        listener.close();
        server.close();
        if (bot != null) bot.close();
    }
}
