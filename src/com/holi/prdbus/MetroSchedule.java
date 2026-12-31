package com.holi.prdbus;
import java.util.*;
/** One offline service model for both arrival labels and marker interpolation. Estimates, not live trains. */
final class MetroSchedule {
    final double[] offsets;
    final List<Integer> departures = new ArrayList<>();
    final boolean forward;
    private final List<MetroDataSource.Station> stations;
    private final String service;
    private final BoardTimes[] times;

    private static boolean stationWindow(MetroDataSource.Station s, boolean forward) {
        return MetroTimes.validTime(forward ? s.first : s.firstR)
                && MetroTimes.validTime(forward ? s.last : s.lastR);
    }

    static boolean hasWindow(MetroDataSource.MetroLine line, int index, boolean forward) {
        if (index < 0 || index >= line.stations.size()) return false;
        if (stationWindow(line.stations.get(index), forward)) return true;
        MetroDataSource.Station endpoint = line.stations.get(forward ? 0 : line.stations.size()-1);
        return (MetroTimes.validTime(forward ? endpoint.first : endpoint.firstR)
                        || MetroTimes.validTime(forward ? line.firstTime : line.firstTimeR))
                && (MetroTimes.validTime(forward ? endpoint.last : endpoint.lastR)
                        || MetroTimes.validTime(forward ? line.lastTime : line.lastTimeR));
    }

    boolean hasTimes(int index) {
        return index >= 0 && index < stations.size()
                && (!departures.isEmpty() || stationWindow(stations.get(index),forward));
    }

    private static final class BoardTimes {
        final List<Integer> minutes;
        final double offset;
        BoardTimes(List<Integer> minutes, double offset) {
            this.minutes = minutes;
            this.offset = offset;
        }
    }

    // Keep through trains aligned to the line. A short working may start earlier
    // at this station, or the final service may finish here before the line does.
    private BoardTimes boardTimes(int rawIndex) {
        if (times[rawIndex] != null) return times[rawIndex];
        int index = forward ? rawIndex : offsets.length-rawIndex-1;
        MetroDataSource.Station station = stations.get(rawIndex);
        if (index == 0 || index == offsets.length-1 || !stationWindow(station,forward))
            return times[rawIndex] = new BoardTimes(departures, offsets[index]);
        int first = MetroTimes.toMinutes(forward ? station.first : station.firstR);
        int last = MetroTimes.toMinutes(forward ? station.last : station.lastR);
        if (last < first) last += 1440;
        int shift = (int)Math.round(offsets[index]);
        if (!departures.isEmpty() && departures.get(0)+shift == first
                && departures.get(departures.size()-1)+shift == last)
            return times[rawIndex] = new BoardTimes(departures, offsets[index]);

        List<Integer> local = new ArrayList<>();
        if (departures.isEmpty()) {
            fill(local, first, last, service);
        } else {
            local.add(first);
            for (int departure : departures) {
                int at = departure+shift;
                if (at <= first) continue;
                if (at >= last) break;
                fillGap(local, at, service);
                if (at-local.get(local.size()-1) >= 2 && last-at >= 2) local.add(at);
            }
            fillGap(local, last, service);
            if (last > first) local.add(last);
        }
        return times[rawIndex] = new BoardTimes(local, 0);
    }

    private static void fillGap(List<Integer> local, int until, String service) {
        int old = local.get(local.size()-1);
        int step = MetroTimes.intervalAt(old,service);
        while (step > 0 && until-old >= step + Math.max(2,step/2)) {
            old += step;
            local.add(old);
            step = MetroTimes.intervalAt(old,service);
        }
    }

    MetroSchedule(MetroDataSource.MetroLine line, List<MetroDataSource.Station> raw, boolean forward, double speed) {
        this.forward=forward; offsets=new double[raw.size()];
        stations=raw; service=line.name; times=new BoardTimes[raw.size()];
        if(raw.isEmpty())return;
        MetroDataSource.Station origin=raw.get(forward?0:raw.size()-1);
        String first=forward?origin.first:origin.firstR, last=forward?origin.last:origin.lastR;
        if(!MetroTimes.validTime(first))first=forward?line.firstTime:line.firstTimeR;
        if(!MetroTimes.validTime(last))last=forward?line.lastTime:line.lastTimeR;
        if(!MetroTimes.validTime(first)||!MetroTimes.validTime(last))return;
        int start=MetroTimes.toMinutes(first), end=MetroTimes.toMinutes(last);
        if(end<start)end+=1440;
        for(int i=1;i<raw.size();i++){
            MetroDataSource.Station a=raw.get(forward?i-1:raw.size()-i), b=raw.get(forward?i:raw.size()-i-1);
            double next=offsets[i-1]+MetroTimes.travelMinutes(a,b,forward,speed);
            String hint=forward?b.first:b.firstR;
            if(MetroTimes.validTime(hint)){
                int delta=MetroTimes.toMinutes(hint)-start; if(delta<0)delta+=1440;
                // A station's first train may start from a different terminal.
                double tolerance = Math.max(1, (next - offsets[i-1]) * .35);
                if(delta>offsets[i-1] && Math.abs(delta-next)<=tolerance)next=delta;
            }
            offsets[i]=next;
        }
        fill(departures,start,end,line.name);
    }
    private static void fill(List<Integer> departures, int start, int end, String service) {
        for(int time=start;time<=end && departures.size()<1500;){
            departures.add(time);int step=MetroTimes.intervalAt(time,service);if(step<=0)break;time+=step;
        }
        if (!departures.isEmpty() && departures.get(departures.size()-1) < end) {
            int lastIndex = departures.size() - 1;
            int previous = departures.get(lastIndex);
            int minimumGap = Math.max(2, MetroTimes.intervalAt(previous, service) / 2);
            if (lastIndex > 0 && end - previous < minimumGap) departures.set(lastIndex, end);
            else departures.add(end);
        }
    }
    double serviceNow(double now) {
        if(departures.isEmpty())return now;
        if(now<departures.get(0) && now+1440<=departures.get(departures.size()-1)+offsets[offsets.length-1])return now+1440;
        return now;
    }
    int waitingMinutes(int rawIndex,double ready,String lineName) {
        if (rawIndex < 0 || rawIndex >= offsets.length) return 0;
        BoardTimes board = boardTimes(rawIndex);
        List<Integer> slots = board.minutes;
        if (slots.isEmpty()) return Math.max(1,(MetroTimes.intervalAt((int)(ready%1440),lineName)+1)/2);
        double terminal = ready - board.offset;
        int first = slots.get(0);
        int day = (int) Math.floor((terminal - first) / 1440.0);
        int low = 0, high = slots.size();
        while (low < high) {
            int mid = (low + high) >>> 1;
            if (day * 1440 + slots.get(mid) + board.offset < ready) low = mid + 1;
            else high = mid;
        }
        int next = low < slots.size() ? slots.get(low) : first + 1440;
        return Math.max(0, (int) Math.ceil(day * 1440 + next + board.offset - ready));
    }

    List<String> arrivals(int rawIndex,double now,int count){
        List<String> result=new ArrayList<>();
        if(rawIndex<0 || rawIndex>=offsets.length || count<=0)return result;
        BoardTimes board = boardTimes(rawIndex);
        List<Integer> slots = board.minutes;
        if (slots.isEmpty()) return result;
        if (now>=0 && now<slots.get(0)+board.offset && now+1440<=slots.get(slots.size()-1)+board.offset)
            now+=1440;
        for (int departure : slots) {
            int time = (int)Math.round(departure+board.offset);
            if(time>=now){result.add(MetroTimes.formatTime(time));if(result.size()>=count)break;}
        }
        return result;
    }
    List<Double> positions(double now){
        List<Double> result=new ArrayList<>(); if(offsets.length<2)return result;
        double[] lead = new double[offsets.length - 1];
        Arrays.fill(lead, -1);
        now=serviceNow(now);
        for(int departure:departures){
            double elapsed=now-departure;
            if(elapsed<0 || elapsed>offsets[offsets.length-1])continue;
            int i=0;while(i<offsets.length-2 && offsets[i+1]<=elapsed)i++;
            double span=offsets[i+1]-offsets[i];
            double pos=i+(span>0?(elapsed-offsets[i])/span:0);
            lead[i] = Math.max(lead[i], pos);
        }
        for (double position : lead) if (position >= 0) result.add(position);
        return result;
    }
}
