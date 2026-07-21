import java.io.*;
import java.nio.file.*;
import java.util.*;

/**
 * Convert a Ropke-Cordeau (RC) PDPTW instance into the Li & Lim format that
 * pdp.data.PDPTWInstance.loadFromFile expects.
 *
 * RC format (per Readme.txt):
 *   line 1:  <ignore> <nRequests> <ignore> <capacity> <ignore>
 *   then 2n+2 node lines, each: <id> <x> <y> <service> <demand> <twStart> <twEnd>
 *   node 0        = start depot, node 2n+1 = end depot (same location),
 *   nodes 1..n    = pickups,      nodes n+1..2n = deliveries.
 *
 * Li & Lim format expected by the loader:
 *   line 1:  <numVehicles> <capacity> <T>
 *   then customer lines (9 fields):
 *     <custNo> <x> <y> <demand> <ready> <due> <service> <pickupOf> <depotIdx>
 *   where custNo 0 is the depot, pickups have pickupOf=0, and a delivery's
 *   pickupOf equals its pickup's custNo.
 */
public class ConvertRC {
    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: ConvertRC <in.rc> <out.ll> [numVehicles]");
            System.exit(1);
        }
        List<String> lines = Files.readAllLines(Paths.get(args[0]));

        String hdr = null;
        List<String[]> nodes = new ArrayList<>();
        for (String l : lines) {
            l = l.trim();
            if (l.isEmpty() || l.startsWith("//") || l.startsWith("#")) continue;
            String[] p = l.split("\\s+");
            if (hdr == null) { hdr = l; continue; }
            if (p.length >= 7) nodes.add(p);
        }
        String[] h = hdr.split("\\s+");
        int totalN = Integer.parseInt(h[1]);   // total requests in the file
        double cap = Double.parseDouble(h[3]);
        int nVeh = (args.length >= 3) ? Integer.parseInt(args[2]) : Integer.parseInt(h[0]);
        // Optional 4th arg: keep only the first K requests (for a smaller subset).
        int n = (args.length >= 4) ? Math.min(totalN, Integer.parseInt(args[3])) : totalN;

        String[] depot = null;
        for (String[] p : nodes) if (Integer.parseInt(p[0]) == 0) { depot = p; break; }
        if (depot == null) throw new IOException("no depot (id 0) in " + args[0]);

        StringBuilder sb = new StringBuilder();
        sb.append(nVeh).append(' ').append((int) cap).append(" 1\n");
        // Depot line (custNo 0)
        sb.append("0 ").append(depot[1]).append(' ').append(depot[2])
          .append(" 0 0 ").append((int) Double.parseDouble(depot[6]))
          .append(" 0 0 0\n");

        for (int i = 1; i <= n; i++) {
            String[] pk = null, dl = null;
            for (String[] p : nodes) {
                int id = Integer.parseInt(p[0]);
                if (id == i) pk = p;
                // In the RC format the delivery of request i is at node totalN + i
                // (nodes 1..totalN are pickups, totalN+1..2*totalN are deliveries),
                // independent of how many requests we keep in the subset.
                else if (id == totalN + i) dl = p;
            }
            if (pk == null || dl == null)
                throw new IOException("missing node for request " + i);
            // pickup: custNo x y demand ready due service pickupOf(0) depotIdx(0)
            sb.append(pk[0]).append(' ').append(pk[1]).append(' ').append(pk[2]).append(' ')
              .append(pk[4]).append(' ').append(pk[5]).append(' ').append(pk[6]).append(' ')
              .append(pk[3]).append(" 0 0\n");
            // delivery: pickupOf = i
            sb.append(dl[0]).append(' ').append(dl[1]).append(' ').append(dl[2]).append(' ')
              .append(dl[4]).append(' ').append(dl[5]).append(' ').append(dl[6]).append(' ')
              .append(dl[3]).append(' ').append(i).append(" 0\n");
        }
        Files.write(Paths.get(args[1]), sb.toString().getBytes());
        System.out.println("Converted " + args[0] + " -> " + args[1]
                + "  (" + n + " requests, " + nVeh + " vehicles, cap " + (int) cap + ")");
    }
}
