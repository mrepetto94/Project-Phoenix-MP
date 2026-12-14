#!/usr/bin/env bash
# Deterministic protocol/authorization tests. This never imports CoreBluetooth.
set -euo pipefail
source_dir="$(cd "$(dirname "$0")/../iosApp/PhoenixApp/P1Watch" && pwd)"
generate() {
    cat "$source_dir/P1RadioCodec.swift"
    cat <<'SWIFT'

var assertions = 0
func verify(_ result: Bool, _ note: String, line: Int = #line) {
    guard result else { fatalError("Line \(line) · \(note)") }
    assertions += 1
}
func wire(_ hex: String) -> Data {
    var chars = hex[...]
    var result = Data()
    while !chars.isEmpty {
        result.append(UInt8(chars.prefix(2), radix: 16)!)
        chars = chars.dropFirst(2)
    }
    return result
}
let info = wire("f51f0001001f00a85dc30002ee00140a0600000000000000000000000982fa")
let status = wire("f50f000902000000000000003c28fa")
let ack = wire("f50a00d00502008f69fa")
let poll = wire("f5080009041677fa")
let start = wire("f50800050499c2fa")
let stop = wire("f508000502eee2fa")
let idle = wire("f529000904020206060000005000500031003100830085000000000000000000000000000081f00ffa")
let ten = wire("f5280009040404060600000064006400310031000000000000000000000000000000000000695bfa")
func sample(_ kg: Int, _ phase: UInt8 = 2, _ a: Int = 0, _ b: Int = 0,
            other: Int? = nil, mode: UInt8 = 6, lastLoad: Int = 49) -> Data {
    var payload = [UInt8](repeating: 0, count: 34)
    payload.replaceSubrange(0..<6, with: [9,4,phase,phase,6,mode])
    for (index, word) in [kg * 10, (other ?? kg) * 10, 49, lastLoad, a, b].enumerated() {
        payload[8 + index*2] = UInt8(word >> 8)
        payload[9 + index*2] = UInt8(word & 255)
    }
    return P1Wire.frame(payload)
}
verify(P1Wire.decode(idle) != nil, "escaped captured idle")
verify(P1Wire.decode(ten) != nil, "captured moving")
verify(P1Wire.decode(wire("f50a00d00502008f68fa")) == nil, "bad CRC")
verify(P1Wire.decode(ack.dropLast()) == nil, "truncated ACK")
verify(P1Wire.frame([5,6,0,100]) == wire("f50b000506006475f00cfa"), "escaping")
verify(P1Wire.matches(name: "P1 Max", service: true, vendor: Data([47,145,0,31,1,2,3,4])), "vendor match")
verify(!P1Wire.matches(name: "P1 Max", service: true, vendor: Data([47,145,0,30,1,2,3,4])), "wrong type")
verify(!P1Wire.matches(name: "P1 Max", service: false, vendor: Data([47,145,0,31,1,2,3,4])), "missing service")

struct Rig {
    var radio = P1RadioEngine()
    var time: Int64 = 0
    mutating func send(_ data: Data, then response: Data? = nil, delta: Int64 = 300, line: Int = #line) {
        time += delta
        verify(radio.next(at: time, writable: true) == data, "unexpected write", line: line)
        verify(radio.next(at: time+4, writable: true) == nil, "write not paced", line: line)
        if let response { radio.receive(response, at: time+5) }
    }
    mutating func begin(_ data: Data = sample(2)) {
        send(wire("f507000126d8fa"), then: info)
        send(wire("f5080009026157fa"), then: status)
        send(poll, then: data)
        verify(!radio.canTrial(at: time+6), "single sample")
        send(poll, then: data)
    }
    mutating func trial() {
        begin()
        verify(!radio.start(kg: 2, trial: false, at: time+6), "unverified")
        verify(radio.start(kg: 2, trial: true, at: time+6), "explicit trial")
        send(poll, then: sample(2))
        send(start)
        send(poll, then: sample(2,4))
        verify(radio.trialRunning, "running readback")
    }
    mutating func arm() {
        trial()
        radio.stop(at: time+8, deliberate: true)
        send(stop, then: ack)
        verify(!radio.trialVerified, "ACK alone armed")
        send(poll, then: sample(2))
        send(poll, then: sample(2))
        verify(radio.trialVerified && radio.completed == nil, "trial verification")
    }
}
do {
    var x = Rig()
    x.begin(idle)
    verify(!x.radio.configure(kg: 6, at: x.time+8), "unverified load")
    verify(x.radio.configure(kg: 2, at: x.time+8), "deliberate reduction")
    x.send(poll, then: sample(8,other:7))
    x.send(poll, then: sample(8))
    verify(!x.radio.trialVerified, "no opportunistic arm")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, trial: true, at: x.time+8), "request")
    x.send(poll, then: sample(2))
    x.radio.cancelIntent()
    x.send(poll, then: sample(2))
    verify(!x.radio.canStop, "queued start survived wrist down")
}
do {
    var x = Rig()
    x.trial()
    x.send(poll)
    x.radio.stop(at: x.time+26, deliberate: true)
    x.radio.receive(sample(2), at: x.time+28)
    x.send(stop, then: sample(2))
    x.radio.receive(wire("f50a00d00504006f90fa"), at: x.time+12)
    verify(x.radio.next(at: x.time+910, writable:true) == nil && x.radio.failed && x.radio.uncertain, "late idle or non-Stop ACK accepted")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at: x.time+6, deliberate: false)
    x.send(stop, then: ack)
    x.send(poll, then: sample(2))
    x.send(poll, then: sample(2))
    verify(!x.radio.trialVerified, "automatic stop armed")
}
do {
    var x = Rig()
    x.arm()
    verify(!x.radio.configure(kg: 11, at: x.time+6), "unsupported load")
    verify(!x.radio.configure(kg: 1, at: x.time+6), "below minimum")
    verify(x.radio.configure(kg: 8, at: x.time+6), "load request")
    x.send(poll, then: sample(2))
    x.send(wire("f50a00050600501d44fa"))
    x.send(poll, then: sample(8))
    x.send(poll, then: sample(8))
    verify(!x.radio.start(kg: 7, trial:false, at:x.time+7), "start wrong load")
    verify(x.radio.start(kg: 8, trial:false, at:x.time+8), "set request")
    x.send(poll, then: sample(8))
    x.send(start)
    x.send(poll, then: sample(8,4,10,9))
    verify(x.radio.reps == nil, "asymmetry")
    verify(x.radio.reviewOnDisconnect == nil, "still running")
    x.radio.stop(at:x.time+8, deliberate:true)
    x.send(stop, then: ack)
    x.send(poll, then:sample(8,2,10,9))
    x.send(poll, then:sample(8,2,10,9))
    verify(x.radio.completed == nil && x.radio.settling, "early completion")
    let early = x.radio.reviewOnDisconnect
    verify(early?.kg == 8 && early?.reps == nil, "background during late counters")
    for _ in 0..<21 { x.send(poll, then:sample(8,2,10,10)) }
    verify(x.radio.completed?.reps == 10 && x.radio.completed?.kg == 8, "late counter")
    verify(x.radio.reviewOnDisconnect == x.radio.completed, "completed review preserved")
    verify(!x.radio.canStart(at:x.time+8), "unreviewed set")
    x.radio.consume(id:x.radio.completed!.id)
    verify(x.radio.completed == nil, "consumed")
}
do {
    var x = Rig()
    x.begin(sample(28))
    verify(!x.radio.canConfigure(at:x.time+9), "28 kg manual only")
    x.send(poll, then: sample(28,4,8,8))
    verify(x.radio.reps == 8 && !x.radio.canStop, "manual observation")
    for _ in 0..<23 { x.send(poll, then:sample(28,2,8,8)) }
    verify(x.radio.completed?.reps == 8 && x.radio.completed?.kg == 28, "manual counter")
}
do {
    var x = Rig()
    x.send(P1Wire.info, then: wire("f51f0001001f00a85dc30002ee00140a050000000000000000000000e24ffa"))
    verify(x.radio.failed && !x.radio.connected, "protocol mismatch")
}
do {
    var x = Rig()
    x.begin()
    x.send(poll)
    verify(x.radio.start(kg: 2, trial:true, at:x.time+6), "request while polling")
    x.radio.receive(sample(2), at: x.time+30)
    // A response to a pre-tap poll cannot authorize a write.
    x.send(poll, then: sample(2, mode:8))
    x.send(poll, then: sample(2))
    verify(!x.radio.canStop && !x.radio.trialVerified, "mismatched mode accepted")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, trial:true, at:x.time+6), "stale request")
    x.send(poll, then: sample(2))
    verify(x.radio.next(at:x.time+300, writable:false) == nil, "blocked GATT accepted")
    // The session is still reading, but the 1400ms grant has expired.
    x.send(poll, then:sample(2), delta:1110)
    verify(!x.radio.canStop && !x.radio.busy, "late write retained")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, trial:true, at:x.time+6), "preempt")
    x.send(poll, then:sample(2))
    x.radio.stop(at:x.time+9, deliberate:true)
    x.send(poll, then:sample(2))
    verify(!x.radio.ownsResistance, "Stop before write must preempt")
}
do {
    var x = Rig()
    x.trial()
    x.send(poll)
    // A timed-out poll mandates a Stop, never a second indistinguishable poll.
    x.send(stop, then:ack, delta:901)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(x.radio.failed && !x.radio.trialVerified, "stream loss must invalidate")
}
do {
    var x = Rig()
    x.trial()
    for _ in 0..<32 { x.send(poll, then:sample(2,4)) }
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(!x.radio.trialVerified, "ten second deadline is not a manual Stop")
}
do {
    var x = Rig()
    x.arm()
    verify(x.radio.start(kg:2, trial:false, at:x.time+8), "full set")
    x.send(poll, then:sample(2))
    x.send(start)
    x.send(poll, then:sample(2,4,1,1))
    x.send(poll, then:sample(2,4,2,2,other:4))
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(x.radio.failed && x.radio.completed == nil, "changed load must abort")
}
do {
    var x = Rig()
    x.arm()
    verify(x.radio.start(kg:2, trial:false, at:x.time+8), "full set timeout")
    x.send(poll, then:sample(2))
    x.send(start)
    for _ in 0..<599 { x.send(poll, then:sample(2,4,1,1)) }
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(!x.radio.canStop && !x.radio.running, "180 s deadline")
}
do {
    var x = Rig()
    x.arm()
    verify(x.radio.start(kg:2,trial:false,at:x.time+6), "blocked writer")
    x.send(poll,then:sample(2))
    verify(x.radio.next(at:x.time+300, writable:false)==nil, "blocked writer emitted")
    let resumed = x.radio.next(at:x.time+1201, writable:true)
    verify(resumed != start && x.radio.failed, "writer resurrected after timeout")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2,trial:true,at:x.time+6), "delayed trial")
    x.send(poll,then:sample(2))
    x.send(start)
    x.radio.stop(at:x.time+10, deliberate:true)
    x.send(stop,then:ack)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(!x.radio.trialVerified, "pre-running tap is not release proof")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at:x.time+6, deliberate:true)
    x.send(stop,then:ack)
    x.send(poll,then:sample(2,other:3))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.trialVerified, "mismatched release proof")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at:x.time+6, deliberate:true)
    x.send(stop,then:ack)
    for _ in 0..<8 { x.send(poll,then:sample(2,lastLoad:53)) }
    verify(x.radio.next(at:x.time+107,writable:true) == nil && x.radio.uncertain, "release without cable rest")
}
do {
    var x = Rig()
    x.begin(sample(35))
    x.send(poll,then:sample(35,4,8,8))
    x.send(poll,then:sample(35,4,7,7))
    for _ in 0..<23 { x.send(poll,then:sample(35,2,8,8)) }
    verify(x.radio.completed?.reps == nil, "regressed counters silently accepted")
}
do {
    var x = Rig()
    x.arm()
    verify(x.radio.start(kg:2,trial:false,at:x.time+6), "interruption control")
    x.send(poll,then:sample(2))
    x.send(start)
    x.send(poll,then:sample(2,4,1,1))
    // A timer suspended across a long sleep must write only a Stop when it wakes.
    x.send(stop,then:ack,delta:200000)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.trialVerified, "stale after suspension")
}
do {
    var x = Rig()
    x.arm()
    verify(x.radio.start(kg:2,trial:false,at:x.time+6), "ramp")
    x.send(poll,then:sample(2))
    x.send(start)
    x.send(poll,then:sample(2,3))
    verify(!x.radio.running && x.radio.canStop, "transitional phase is not running")
    x.send(poll,then:sample(2,4,1,1))
    verify(x.radio.running && x.radio.reps == 1, "lost pre-ramp counter baseline")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at:x.time+10,deliberate:true)
    verify(x.radio.next(at:x.time+11,writable:true)==nil, "release must observe pacing")
    // The OS sleeps before the first Stop can be sent on this connection.
    x.send(stop,then:ack,delta:4500)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.trialVerified, "suspended release authorized a trial")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at:x.time+10,deliberate:true)
    verify(x.radio.next(at:x.time+300,writable:false)==nil, "backpressure ignored")
    x.send(stop,delta:2000)
    verify(x.radio.next(at:x.time+1000,writable:true)==nil && x.radio.failed && x.radio.uncertain,
           "repeated a delivered Stop after ACK timeout")
}
do {
    var x = Rig()
    x.trial()
    x.radio.stop(at:x.time+10,deliberate:true)
    verify(x.radio.next(at:x.time+300,writable:false)==nil, "backpressure ignored")
    verify(x.radio.next(at:x.time+910,writable:false)==nil && x.radio.failed && x.radio.uncertain,
           "held a blocked release indefinitely")
    verify(x.radio.next(at:x.time+911,writable:true)==nil, "replayed after terminal failure")
}
print("OK (\(assertions) checks, watchOS radio state machine, no Bluetooth)")
SWIFT
}
if [[ "${1:-}" == "--emit-swift" ]]; then
    generate
else
    generate | swift -swift-version 5 -
fi
