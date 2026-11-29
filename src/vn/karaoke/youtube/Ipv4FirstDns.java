package vn.karaoke.youtube;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

import okhttp3.Dns;

/**
 * v1.0.50: IPv4-FIRST DNS for every YouTube request.
 *
 * PROVEN live 2026-11-29: YouTube's HLS segment URLs are bound to the
 * IP that minted them — a segment URL embedding ip=&lt;IP-A&gt; fetched
 * from IP-B answers 403, while the same URL fetched from IP-A answers
 * 206. The box is dual-stack (IPv4 + IPv6, FPT) and every new socket
 * races both families (Happy Eyeballs), so a manifest minted over one
 * family and segments fetched over the other 403 — which is why one
 * video plays and the next one does not, in the same minute. Forcing
 * ONE family everywhere (the player request, the manifest fetch AND
 * the segment fetch) makes mint-time IP == fetch-time IP again.
 *
 * This Dns sorts the system answer so IPv4 addresses come first and
 * IPv6 follows; when the host has NO IPv4 address it returns the
 * system order untouched (never empty — a host that only resolves to
 * IPv6 must still work). Used by HttpClients.youtube(), which backs
 * YoutubeApi, ExoPlayer (OkHttpDataSource) and the /stream proxy.
 */
public final class Ipv4FirstDns implements Dns {
    public static final Ipv4FirstDns INSTANCE = new Ipv4FirstDns();

    private Ipv4FirstDns() { }

    @Override
    public List<InetAddress> lookup(String hostname) throws UnknownHostException {
        List<InetAddress> all = Dns.SYSTEM.lookup(hostname);
        if (all == null || all.isEmpty()) return all;
        List<InetAddress> v4 = new ArrayList<InetAddress>();
        List<InetAddress> rest = new ArrayList<InetAddress>();
        for (InetAddress a : all) {
            if (a instanceof Inet4Address) v4.add(a);
            else rest.add(a);
        }
        if (v4.isEmpty()) return all;
        v4.addAll(rest);
        return v4;
    }
}
