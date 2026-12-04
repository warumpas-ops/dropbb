package com.dropbb.app;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class NetworkHelper {

    public static class NetEndpoint {
        public final String iface;
        public final String ip;

        public NetEndpoint(String iface, String ip) {
            this.iface = iface;
            this.ip = ip;
        }
    }

    public static List<NetEndpoint> getLocalIPv4Addresses() {
        List<NetEndpoint> results = new ArrayList<NetEndpoint>();
        try {
            List<NetworkInterface> interfaces = Collections.list(NetworkInterface.getNetworkInterfaces());
            for (NetworkInterface nif : interfaces) {
                try {
                    if (!nif.isUp() || nif.isLoopback()) continue;
                } catch (Exception ignored) {}

                String name = nif.getName() != null ? nif.getName() : "net";
                for (InetAddress addr : Collections.list(nif.getInetAddresses())) {
                    if (!addr.isLoopbackAddress() && addr instanceof Inet4Address) {
                        String ip = addr.getHostAddress();
                        if (ip != null && !ip.startsWith("127.")) {
                            String lower = name.toLowerCase();
                            if (lower.contains("nap") || lower.contains("bnep") || lower.contains("bt") || lower.contains("pan")) {
                                results.add(0, new NetEndpoint(name, ip));
                            } else {
                                results.add(new NetEndpoint(name, ip));
                            }
                        }
                    }
                }
            }
        } catch (Exception ignored) {}
        return results;
    }
}
