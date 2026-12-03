package org.shramko.goggleslink.probe;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;

/** Discovers the Goggles 3's built-in UPnP MediaRenderer; no USB or goggles modifications. */
final class DlnaCast {
    private static final String SERVICE = "urn:schemas-upnp-org:service:AVTransport:1";
    final String name;
    final URL control;
    final URL descriptionUrl;
    final InetAddress address;

    private DlnaCast(String name, URL control, URL descriptionUrl, InetAddress address) {
        this.name = name; this.control = control; this.descriptionUrl = descriptionUrl; this.address = address;
    }

    static DlnaCast discover(Context context, String ipHint) throws Exception {
        if (ipHint != null && (ipHint.startsWith("http://")
                || ipHint.matches("(?:\\d{1,3}\\.){3}\\d{1,3}:\\d{1,5}"))) {
            URL description = new URL(ipHint.startsWith("http://") ? ipHint : "http://" + ipHint + "/");
            if (!description.getHost().matches("(?:\\d{1,3}\\.){3}\\d{1,3}"))
                throw new IllegalArgumentException("Gebruik een lokaal IPv4-adres voor de Goggles");
            InetAddress address = InetAddress.getByName(description.getHost());
            if (!address.isSiteLocalAddress()) throw new IllegalArgumentException("Goggles-adres is niet lokaal");
            DlnaCast target = readDescription(description, address);
            if (target == null) throw new IllegalStateException("Dit adres is geen Goggles 3-videontvanger");
            return target;
        }
        WifiManager wifi = (WifiManager) context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        int ip = wifi.getConnectionInfo().getIpAddress();
        Set<InetAddress> locals = new LinkedHashSet<>();
        if (ip != 0) {
            byte[] raw = {(byte) ip, (byte) (ip >>> 8), (byte) (ip >>> 16), (byte) (ip >>> 24)};
            locals.add(InetAddress.getByAddress(raw));
        }
        // A phone hotspot uses a separate Wi-Fi interface and getConnectionInfo()
        // commonly returns 0 when there is no upstream Wi-Fi connection.
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces != null) for (NetworkInterface iface : Collections.list(interfaces)) {
            String name = iface.getName().toLowerCase(java.util.Locale.ROOT);
            if (!(name.startsWith("wlan") || name.startsWith("swlan")
                    || name.startsWith("ap") || name.startsWith("wifi")) || !iface.isUp()) continue;
            for (InetAddress address : Collections.list(iface.getInetAddresses())) {
                if (address.getAddress().length == 4 && address.isSiteLocalAddress()) locals.add(address);
            }
        }
        if (locals.isEmpty()) throw new IllegalStateException("Geen wifi- of hotspotadres op de Fold");
        WifiManager.MulticastLock lock = wifi.createMulticastLock("GogglesLinkDiscovery");
        lock.setReferenceCounted(false);
        lock.acquire();
        try {
            int totalReplies = 0;
            for (InetAddress local : locals) {
                Log.i("GogglesProbe", "WiFi-zoekactie vanaf " + local.getHostAddress()
                        + (ipHint == null ? "" : " naar " + ipHint));
                try (DatagramSocket socket = new DatagramSocket(new InetSocketAddress(local, 0))) {
                    socket.setSoTimeout(700);
                    boolean directed = ipHint != null && !ipHint.isBlank();
                    if (directed && !ipHint.matches("(?:\\d{1,3}\\.){3}\\d{1,3}"))
                        throw new IllegalArgumentException("Ongeldig IP-adres voor de Goggles");
                    InetAddress multicast = InetAddress.getByName(directed ? ipHint : "239.255.255.250");
                    String[] searches = {SERVICE, "urn:schemas-upnp-org:device:MediaRenderer:1", "ssdp:all"};
                    for (int repeat = 0; repeat < 2; repeat++) {
                        for (String search : searches) {
                            String request = "M-SEARCH * HTTP/1.1\r\nHOST: " + multicast.getHostAddress() + ":1900\r\n"
                                    + "MAN: \"ssdp:discover\"\r\n"
                                    + (directed ? "" : "MX: 2\r\n") + "ST: " + search + "\r\n\r\n";
                            byte[] data = request.getBytes(StandardCharsets.US_ASCII);
                            socket.send(new DatagramPacket(data, data.length, multicast, 1900));
                        }
                    }
                    Set<String> locations = new HashSet<>();
                    DlnaCast found = null;
                    int replies = 0;
                    long until = System.currentTimeMillis() + 6000;
                    while (System.currentTimeMillis() < until) {
                        byte[] data = new byte[8192];
                        DatagramPacket reply = new DatagramPacket(data, data.length);
                        try { socket.receive(reply); } catch (java.net.SocketTimeoutException ignored) { continue; }
                        replies++;
                        if (directed && !reply.getAddress().equals(multicast)) continue;
                        String packet = new String(data, 0, reply.getLength(), StandardCharsets.UTF_8);
                        for (String line : packet.split("\\r?\\n")) {
                            if (!line.regionMatches(true, 0, "LOCATION:", 0, 9)) continue;
                            String location = line.substring(9).trim();
                            if (!locations.add(location)) continue;
                            try {
                                URL url = new URL(location);
                                if (!"http".equalsIgnoreCase(url.getProtocol())
                                        || !url.getHost().equals(reply.getAddress().getHostAddress())) continue;
                                DlnaCast candidate = readDescription(url, reply.getAddress());
                                if (candidate == null) continue;
                                if (found != null && !found.address.equals(candidate.address))
                                    throw new IllegalStateException("Meerdere Goggles gevonden; kies er één handmatig");
                                found = candidate;
                            } catch (IllegalStateException e) { throw e; }
                            catch (Exception e) { Log.i("GogglesProbe", "SSDP-omschrijving overgeslagen: " + e); }
                        }
                    }
                    if (found != null) return found;
                    totalReplies += replies;
                } catch (java.net.SocketException e) {
                    Log.w("GogglesProbe", "Zoeken via " + local.getHostAddress() + " mislukt", e);
                }
            }
            throw new IllegalStateException("Geen Goggles 3 op wifi of hotspot gevonden (" + totalReplies
                    + " zoekantwoorden); open Meer > Wireless Streaming");
        } finally { lock.release(); }
    }

    private static DlnaCast readDescription(URL location, InetAddress address) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) location.openConnection();
        conn.setConnectTimeout(1500); conn.setReadTimeout(1500);
        Document doc;
        try (InputStream input = conn.getInputStream()) {
            DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
            factory.setNamespaceAware(true);
            try { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true); }
            catch (javax.xml.parsers.ParserConfigurationException ignored) { /* Android XML parser varies. */ }
            try { factory.setFeature("http://xml.org/sax/features/external-general-entities", false); }
            catch (javax.xml.parsers.ParserConfigurationException ignored) { /* Keep processing a LAN-only renderer. */ }
            doc = factory.newDocumentBuilder().parse(input);
        } finally { conn.disconnect(); }
        String name = firstText(doc.getDocumentElement(), "friendlyName");
        if (name == null || !name.startsWith("Goggles 3")) return null;
        NodeList services = doc.getElementsByTagNameNS("*", "service");
        for (int i = 0; i < services.getLength(); i++) {
            Element service = (Element) services.item(i);
            if (!SERVICE.equals(firstText(service, "serviceType"))) continue;
            String path = firstText(service, "controlURL");
            if (path == null) continue;
            URL control = new URL(location, path);
            if (!control.getHost().equals(address.getHostAddress())) continue;
            return new DlnaCast(name, control, location, address);
        }
        return null;
    }

    private static String firstText(Element parent, String localName) {
        NodeList nodes = parent.getElementsByTagNameNS("*", localName);
        return nodes.getLength() == 0 ? null : nodes.item(0).getTextContent().trim();
    }

    void start(URL media) throws Exception {
        String resource = escape(media.toString());
        String didl = "<DIDL-Lite xmlns=\"urn:schemas-upnp-org:metadata-1-0/DIDL-Lite/\""
                + " xmlns:dc=\"http://purl.org/dc/elements/1.1/\""
                + " xmlns:upnp=\"urn:schemas-upnp-org:metadata-1-0/upnp/\">"
                + "<item id=\"goggleslink-live\" parentID=\"0\" restricted=\"1\">"
                + "<dc:title>Fold scherm</dc:title><upnp:class>object.item.videoItem</upnp:class>"
                + "<res protocolInfo=\"http-get:*:video/mp2t:DLNA.ORG_OP=00;DLNA.ORG_CI=1;"
                + "DLNA.ORG_FLAGS=01100000000000000000000000000000\">"
                + resource + "</res></item></DIDL-Lite>";
        try { soap("Stop", "<InstanceID>0</InstanceID>"); } catch (Exception ignored) {}
        soap("SetAVTransportURI", "<InstanceID>0</InstanceID><CurrentURI>" + resource
                + "</CurrentURI><CurrentURIMetaData>" + escape(didl) + "</CurrentURIMetaData>");
        try {
            soap("Play", "<InstanceID>0</InstanceID><Speed>1</Speed>");
        } catch (java.net.SocketTimeoutException e) {
            // Some Goggles firmware keeps this SOAP request open while it pulls the live URL.
            // The HTTP media request and the image in the lenses are the actual playback checks.
            Log.w("GogglesProbe", "Play-antwoord blijft uit; live videostream blijft beschikbaar");
        }
    }

    void stop() {
        try { soap("Stop", "<InstanceID>0</InstanceID>"); } catch (Exception ignored) {}
    }

    private void soap(String action, String arguments) throws Exception {
        String body = "<?xml version=\"1.0\" encoding=\"utf-8\"?>"
                + "<s:Envelope xmlns:s=\"http://schemas.xmlsoap.org/soap/envelope/\""
                + " s:encodingStyle=\"http://schemas.xmlsoap.org/soap/encoding/\"><s:Body>"
                + "<u:" + action + " xmlns:u=\"" + SERVICE + "\">" + arguments + "</u:" + action + ">"
                + "</s:Body></s:Envelope>";
        HttpURLConnection conn = (HttpURLConnection) control.openConnection();
        conn.setConnectTimeout(3000); conn.setReadTimeout("SetAVTransportURI".equals(action) ? 45000 : 5000);
        conn.setRequestMethod("POST");
        conn.setRequestProperty("Content-Type", "text/xml; charset=utf-8");
        conn.setRequestProperty("SOAPACTION", "\"" + SERVICE + "#" + action + "\"");
        conn.setDoOutput(true);
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        conn.setFixedLengthStreamingMode(bytes.length);
        try {
            try (OutputStream out = conn.getOutputStream()) { out.write(bytes); }
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300)
                throw new IllegalStateException(action + " antwoordde HTTP " + status);
        } finally { conn.disconnect(); }
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
                .replace("\"", "&quot;").replace("'", "&apos;");
    }
}
