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
let startAck = wire("f50a00d00504006f90fa")
let stop = wire("f508000502eee2fa")
let idle = wire("f529000904020206060000005000500031003100830085000000000000000000000000000081f00ffa")
let ten = wire("f5280009040404060600000064006400310031000000000000000000000000000000000000695bfa")
func sample(_ kg: Int, _ phase: UInt8 = 2, _ a: Int = 0, _ b: Int = 0,
            other: Int? = nil, mode: UInt8 = 6, lastLoad: Int = 49, firstMode: UInt8 = 6) -> Data {
    var payload = [UInt8](repeating: 0, count: 34)
    payload.replaceSubrange(0..<6, with: [9,4,phase,phase,firstMode,mode])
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
        verify(!radio.canStart(at: time+6), "single sample")
        send(poll, then: data)
    }
    mutating func beginSet(_ mode: String = "Standard", _ code: UInt8 = 6, _ kg: Int = 2) {
        let rest = sample(kg, mode:code, firstMode:code)
        begin(rest)
        verify(radio.canStart(at: time+6) && !radio.canStop, "cold connection idle")
        verify(radio.start(kg: kg, mode:mode, at: time+6), "direct set request")
        verify(!radio.start(kg: kg, mode:mode, at: time+7), "duplicate start intent")
        send(poll, then: rest)
        send(start, then:startAck)
        verify(radio.canStop && !radio.running && !radio.canStart(at:time+6), "Start ACK is not motion")
        send(poll, then: sample(kg,4,mode:code,firstMode:code))
        verify(radio.running && radio.ownsResistance && !radio.canConfigure(at:time+6), "running readback")
    }
}
func configAck(_ mode: UInt8, _ result: UInt8 = 0) -> Data {
    P1Wire.frame([0xd0,5,mode,result])
}
// Recalculate the CRC after changing each advertised capability. An intact
// packet for a different range must not pass the P1 Max handshake.
for index in 11...15 {
    var payload = Array(info.dropFirst(3).dropLast(3))
    payload[index-3] ^= 1
    var x = Rig()
    x.send(P1Wire.info, then:P1Wire.frame(payload))
    verify(x.radio.failed && !x.radio.connected, "equipment range mismatch")
}
// Independent synthetic vectors: a payload byte and both CRC bytes need
// escaping at 25 kg; the high byte changes at 26 and again at 52.
for (kg,hex) in [(24,"f50b00050600f000609efa"), (25,"f50d00050600f00af009f00efa"),
                 (26,"f50a00050601040e9efa"), (50,"f50b00050601f0046a8afa"),
                 (51,"f50c00050601f00ef003eafa"), (52,"f50a000506020810a2fa")] {
    var x = Rig()
    x.begin()
    verify(x.radio.configure(kg:kg,at:x.time+8), "multi-byte weight")
    x.send(poll, then:sample(2))
    x.send(wire(hex), then:configAck(6))
    x.send(poll, then:sample(kg))
    x.send(poll, then:sample(kg))
    verify(x.radio.kg == kg && x.radio.canStart(at:x.time+8) && !x.radio.canStop, "multi-byte readback")
}
// Actual idle replies from the VT Fit trace (10 December, packets 349, 357, 420).
let eccentric = wire("f5280009040202080800000064006400310031000000000000000000000000000000000000e085fa")
let chain = wire("f52900090402020a0a00000096009600310031000000000000000000000000000000000000f00aadfa")
let speed = wire("f52c00090402020d0d000000c800c800310031000000000000000000000000f00ff0080000f00ff00fe46cfa")
let modes: [(String,Int,UInt8,Data,Data)] = [
    ("Standard",2,6,wire("f50a0005060014364bfa"),sample(2)),
    ("Eccentric",10,8,wire("f50a000508006405b4fa"),eccentric),
    ("Chain",15,10,wire("f50a00050a00969965fa"),chain),
    ("Speed",20,13,wire("f50a00050d00c8be12fa"),speed)
]
verify(P1Wire.modes == modes.map { $0.0 } && P1Wire.presetKG(forMode: "auto") == nil &&
       P1Wire.range(forMode:"auto") == nil, "mode list")
let minima = ["Standard":2, "Eccentric":6, "Chain":10, "Speed":10]
for (mode,kg,code,expected,reply) in modes {
    let minimum = minima[mode]!
    let range = minimum...75
    verify(P1Wire.range(forMode:mode) == range, "unexpected per-cable range")
    verify(P1Wire.presetKG(forMode: mode) == kg, "preset mismatch")
    var x = Rig()
    let origin = mode == "Standard" ? speed : sample(10)
    x.begin(origin)
    for value in -1...76 {
        let allowed = range.contains(value)
        verify(x.radio.canConfigure(kg:value, mode:mode, at:x.time+6) == allowed, "range")
        var probe = x
        verify(probe.radio.configure(kg:value, mode:mode, at:probe.time+6) == allowed, "write range")
        if !allowed { continue }
        probe.send(poll, then:origin)
        let raw = value * 10
        probe.send(P1Wire.frame([5,code,UInt8(raw >> 8),UInt8(raw & 255)]), then:configAck(code))
        let readback = sample(value,mode:code,firstMode:code)
        probe.send(poll, then:readback)
        verify(probe.radio.busy && !probe.radio.canStart(at:probe.time+8), "early readback")
        probe.send(poll, then:readback)
        verify(!probe.radio.busy && probe.radio.kg == value && probe.radio.mode == mode, "wrong pair")
        verify(probe.radio.canStart(at:probe.time+8) && !probe.radio.canStop, "load edit activated set")
        probe.send(poll, then:readback)
        verify(probe.radio.start(kg:value,mode:mode,at:probe.time+8), "confirmed pair refused")
        probe.send(poll, then:readback)
        probe.send(start, then:startAck)
        verify(probe.radio.canStop && !probe.radio.running, "premature motion on ACK")
        probe.send(poll, then:sample(value,4,mode:code,firstMode:code))
        verify(probe.radio.running && probe.radio.ownsResistance, "confirmed motion")
    }
    verify(!x.radio.configure(kg:kg, mode:"Unknown", at:x.time+7), "unknown mode")
    verify(x.radio.configure(kg:kg, mode:mode, at:x.time+8), "mode request")
    x.send(poll, then:origin)
    x.send(expected, then:configAck(code))
    verify(x.radio.busy && !x.radio.canStart(at:x.time+6), "ACK alone committed")
    x.send(poll, then:origin)
    verify(x.radio.busy, "unchanged reading accepted")
    x.send(poll, then:reply)
    verify(x.radio.busy, "one sample confirmed")
    x.send(poll, then:reply)
    verify(!x.radio.busy && x.radio.mode == mode && x.radio.kg == kg, "mode confirmation")
    verify(!x.radio.configure(kg:kg, mode:mode, at:x.time+8), "unchanged mode written")
    verify(x.radio.canStart(at:x.time+8) && !x.radio.canStop, "mode edit activated set")
    x.send(poll, then:reply)
}

// Boundary vectors for both the observed and newly configured pair.
let bounds: [(String, UInt8, String, String)] = [
    ("Standard",6,"f50a0005060014364bfa","f50a00050602eeaeaafa"),
    ("Eccentric",8,"f50a000508003c6dc7fa","f50a00050802eedee2fa"),
    ("Chain",10,"f50a00050a006415acfa","f50b00050a02eecef00afa"),
    ("Speed",13,"f50a00050d00642d88fa","f50b00050d02eef006defa")
]
for (mode,code,minFrame,maxFrame) in bounds {
    let kg = minima[mode]!
    let low = sample(kg,mode:code,firstMode:code)
    let high = sample(75,mode:code,firstMode:code)
    let otherMode = mode == "Standard" ? "Eccentric" : "Standard"
    let otherCode: UInt8 = mode == "Standard" ? 8 : 6
    for invalid in [kg-1,76] {
        var x = Rig()
        x.begin(sample(invalid,mode:code,firstMode:code))
        verify(!x.radio.canConfigure(at:x.time+8) && !x.radio.canStart(at:x.time+8),
               "invalid source pair granted control")
    }
    do {
        var x = Rig()
        x.begin(high)
        verify(x.radio.canStart(at:x.time+8) && !x.radio.ownsResistance, "passive high setting")
        verify(!x.radio.start(kg:kg,mode:mode,at:x.time+8), "incorrect lower kg")
        verify(x.radio.configure(kg:kg,mode:mode,at:x.time+8), "reduce to minimum")
        x.send(poll, then:high)
        x.send(wire(minFrame), then:configAck(code))
        x.send(poll, then:low)
        verify(!x.radio.start(kg:kg,mode:mode,at:x.time+8), "single sample authorized start")
        x.send(poll, then:low)
        verify(x.radio.canStart(at:x.time+8) && !x.radio.canStop, "reduction triggered set")
        x.send(poll, then:low)
    }
    for load in [kg, 75] {
        var x = Rig()
        x.beginSet(mode,code,load)
        // Both limits support full sets. Stable counts must not trigger
        // a fixed ten-second cutoff at either end of the range.
        for _ in 0..<42 { x.send(poll, then:sample(load,4,3,3,mode:code,firstMode:code)) }
        verify(x.radio.running && x.radio.reps == 3, "set cut short after 10 seconds")
        x.radio.stop(at:x.time+8)
        x.send(stop, then:ack)
        verify(x.radio.canStop && !x.radio.canStart(at:x.time+6), "Stop ACK alone released ownership")
        let rest = sample(load,2,3,3,mode:code,firstMode:code)
        x.send(poll, then:rest)
        verify(x.radio.canStop && !x.radio.idle, "single idle released ownership")
        x.send(poll, then:rest)
        verify(!x.radio.canStop && x.radio.settling && !x.radio.canStart(at:x.time+6), "settling allowed Start")
        for _ in 0..<20 { x.send(poll, then:rest) }
        verify(x.radio.completed?.reps == 3 && !x.radio.canStart(at:x.time+6), "review interrupted")
        if let set = x.radio.completed { x.radio.consume(id:set.id) }
        verify(x.radio.canStart(at:x.time+6) && !x.radio.canStop, "review did not return to idle")
        x.send(poll, then:rest)
    }
    var ready = Rig()
    ready.begin(low)
    verify(ready.radio.configure(kg:75,mode:mode,at:ready.time+8), "maximum configuration")
    ready.send(poll,then:low)
    ready.send(wire(maxFrame),then:configAck(code))
    ready.send(poll,then:high)
    verify(!ready.radio.canStart(at:ready.time+8), "single readback authorized maximum")
    ready.send(poll,then:high)
    verify(ready.radio.canStart(at:ready.time+8), "maximum readback")
    verify(!ready.radio.start(kg:75,mode:otherMode,at:ready.time+8), "wrong mode at tap")
    verify(!ready.radio.start(kg:74,mode:mode,at:ready.time+8), "wrong load at tap")
    verify(!ready.radio.start(kg:75,mode:mode,at:ready.time+1400), "stale tap")
    let changed = sample(75,mode:otherCode,firstMode:otherCode)
    do {
        var x = ready
        verify(x.radio.start(kg:75,mode:mode,at:x.time+8), "queue start")
        x.send(poll,then:changed)
        x.send(poll,then:high)
        x.send(poll,then:high)
        verify(!x.radio.canStop && x.radio.canStart(at:x.time+8), "mode change replayed start")
    }
    do {
        var x = ready
        verify(x.radio.configure(kg:75,mode:otherMode,at:x.time+8), "equal kg mode switch")
        x.send(poll,then:high)
        x.send(P1Wire.frame([5,otherCode,2,238]),then:configAck(otherCode))
        x.send(poll,then:changed)
        x.send(poll,then:changed)
        verify(x.radio.canStart(at:x.time+8) && !x.radio.canStop, "mode switch incomplete")
        verify(!x.radio.start(kg:75,mode:mode,at:x.time+8), "accepted previous mode")
        verify(x.radio.start(kg:75,mode:otherMode,at:x.time+8), "confirmed mode unavailable")
        x.send(poll,then:changed)
        x.send(start,then:startAck)
    }
    verify(ready.radio.start(kg:75,mode:mode,at:ready.time+8), "verified maximum")
    ready.send(poll,then:high)
    ready.send(start, then:startAck)
    verify(!ready.radio.running && ready.radio.canStop, "ACK alone indicated active load")
    for duringRelease in [false,true] {
        var x = ready
        if duringRelease {
            x.send(poll,then:sample(75,4,mode:code,firstMode:code))
            x.radio.stop(at:x.time+8)
        } else {
            x.send(poll,then:sample(75,4,mode:otherCode,firstMode:otherCode))
        }
        x.send(stop,then:ack)
        x.send(poll,then:high)
        x.send(poll,then:duringRelease ? changed : high)
        verify(x.radio.failed && x.radio.uncertain && x.radio.completed == nil,
               "wrong mode during activation or release")
    }
    ready.send(poll,then:sample(75,4,3,3,mode:code,firstMode:code))
    verify(ready.radio.running && ready.radio.canStop, "bilateral motion not confirmed")
    ready.radio.stop(at:ready.time+8)
    ready.send(stop, then:ack)
    for _ in 0..<23 { ready.send(poll,then:sample(75,2,3,3,mode:code,firstMode:code)) }
    let set = ready.radio.completed
    verify(set?.mode == mode && set?.kg == 75 && set?.reps == 3, "invalid maximum set record")
}

// A Start already sent always needs release, including on timeout, a
// negative reply, or an early user Stop. No automatic retry.
for (mode,code,_,_) in bounds {
    let kg = minima[mode]!
    let low = sample(kg,mode:code,firstMode:code)
    var pending = Rig()
    pending.begin(low)
    verify(pending.radio.start(kg:kg,mode:mode,at:pending.time+8), "set request")
    pending.send(poll,then:low)
    pending.send(start)
    do {
        var x = pending
        x.radio.receive(configAck(code), at:x.time+8)
        x.radio.receive(sample(kg,4,mode:code,firstMode:code),at:x.time+9)
        verify(x.radio.next(at:x.time+300,writable:true) == nil && !x.radio.running &&
               x.radio.canStop, "poll or motion accepted without Start ACK")
        x.send(stop,then:ack,delta:901)
        x.send(poll,then:low)
        x.send(poll,then:low)
        verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "lost Start ACK")
    }
    do {
        var x = pending
        x.radio.receive(P1Wire.frame([0xd0,5,4,1]), at:x.time+8)
        x.send(stop,then:ack)
        x.send(poll,then:low)
        x.send(poll,then:low)
        verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "negative Start ACK")
    }
    do {
        var x = pending
        x.radio.stop(at:x.time+8)
        x.send(stop, then:startAck)
        verify(x.radio.canStop && !x.radio.running, "late Start ACK reopened a stopped set")
        x.radio.receive(ack,at:x.time+12)
        x.send(poll,then:low)
        x.send(poll,then:low)
        verify(!x.radio.failed && !x.radio.canStop && x.radio.canStart(at:x.time+8) &&
               x.radio.completed == nil, "preempted Start replayed or logged")
        x.send(poll,then:low)
    }
}

// Replay the recorded VT Fit Speed 20 start, motion, Stop, and post-Stop
// telemetry (packets 420–436).
do {
    var x = Rig()
    x.begin(sample(10,mode:13,firstMode:13))
    verify(x.radio.configure(kg:20,mode:"Speed",at:x.time+8), "Speed replay load")
    x.send(poll,then:sample(10,mode:13,firstMode:13))
    x.send(modes[3].3,then:configAck(13))
    x.send(poll,then:speed)
    x.send(poll,then:speed)
    verify(x.radio.start(kg:20,mode:"Speed",at:x.time+8), "Speed replay start")
    x.send(poll,then:speed)
    x.send(start,then:startAck)
    x.send(poll,then:wire("f52a00090404040d0d000000c800c800310031000000000000000000000000000000000000f009f000fa"))
    verify(x.radio.running && x.radio.canStop, "Speed ramp is active despite 49/49")
    x.radio.stop(at:x.time+8)
    x.send(stop,then:ack)
    x.send(poll,then:wire("f52800090402020d0d000000c800c800310031000000000000000000000000000000000000aed6fa"))
    x.send(poll,then:wire("f52800090402020d0d000000c800c80031003100000000000000000000000000070000000137bffa"))
    verify(x.radio.idle && !x.radio.failed && !x.radio.canStop, "Speed release not observed")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.configure(kg:10, mode:"Eccentric", at:x.time+8), "mode selection")
    x.send(poll, then:sample(2))
    x.send(modes[1].3, then:configAck(8))
    x.send(poll, then:eccentric)
    x.send(poll, then:eccentric)
    verify(x.radio.canStart(at:x.time+8) && x.radio.mode == "Eccentric", "mode switch readback")
    verify(x.radio.start(kg:10,mode:"Eccentric",at:x.time+8), "confirmed preset")
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(!x.radio.canStop && x.radio.canStart(at:x.time+8) && x.radio.kg == 2, "stale mode intent")
}
for changed in [sample(10,mode:8),sample(10,other:9),sample(10,4),sample(10,lastLoad:52),eccentric] {
    var x = Rig()
    x.begin(sample(10))
    verify(x.radio.configure(kg:15,mode:"Chain",at:x.time+6), "change while queued")
    x.send(poll, then:changed)
    x.send(poll, then:sample(10))
    verify(!x.radio.busy, "changed baseline replay")
}
do {
    var x = Rig()
    x.begin(eccentric)
    verify(x.radio.configure(kg:15,mode:"Chain",at:x.time+6), "intent")
    x.send(poll, then:eccentric)
    x.radio.cancelIntent()
    x.send(poll, then:eccentric)
    verify(!x.radio.busy && x.radio.mode == "Eccentric", "suspended intent")
}
do {
    var x = Rig()
    x.begin(sample(10))
    verify(x.radio.configure(kg:10, mode:"Eccentric", at:x.time+6), "equal kg transition")
    x.send(poll, then:sample(10))
    x.send(modes[1].3, then:configAck(6))
    x.radio.receive(eccentric, at:x.time+8)
    verify(x.radio.next(at:x.time+910,writable:true) == nil && x.radio.failed, "wrong mode ACK")
}
do {
    var x = Rig()
    x.begin(chain)
    verify(x.radio.configure(kg:20, mode:"Speed", at:x.time+6), "second mode")
    x.send(poll, then:chain)
    x.send(modes[3].3, then:configAck(13,1))
    verify(x.radio.failed && !x.radio.canStart(at:x.time+8), "negative status")
}
do {
    var x = Rig()
    x.begin()
    x.send(poll, then:eccentric)
    verify(!x.radio.canStart(at:x.time+6), "panel mode changed once")
    x.send(poll, then:sample(2))
    verify(!x.radio.canStart(at:x.time+6), "panel mode changed back once")
    x.send(poll, then:sample(2))
    verify(x.radio.canStart(at:x.time+6) && !x.radio.canStop, "panel change did not settle")
}
do {
    var x = Rig()
    x.begin(chain)
    verify(x.radio.canConfigure(kg:8,mode:"Standard",at:x.time+6), "return to Standard")
    verify(!x.radio.configure(kg:10,mode:"Eccentric",at:x.time+1400), "stale mode change")
}
for bad in [sample(10,mode:8),sample(10,other:9,mode:8,firstMode:8),sample(10,4),chain] {
    var x = Rig()
    x.begin(sample(10))
    verify(x.radio.configure(kg:10, mode:"Eccentric", at:x.time+6), "equal kg transition")
    x.send(poll, then:sample(10))
    x.send(modes[1].3, then:configAck(8))
    x.send(poll, then:bad)
    verify(x.radio.failed && !x.radio.canStart(at:x.time+8), "ambiguous telemetry")
}
do {
    var x = Rig()
    x.begin(sample(10))
    verify(x.radio.configure(kg:10,mode:"Eccentric",at:x.time+6), "unchanged kg")
    x.send(poll,then:sample(10))
    x.send(modes[1].3,then:configAck(8))
    for _ in 0..<8 { x.send(poll,then:sample(10)) }
    verify(x.radio.next(at:x.time+101,writable:true) == nil && x.radio.failed, "same kg wrong mode")
}
do {
    var x = Rig()
    x.begin(idle)
    verify(x.radio.canConfigure(kg: 6, at: x.time+8) && x.radio.canStart(at:x.time+8) && !x.radio.canStop, "idle after reconnect")
    verify(x.radio.configure(kg: 2, at: x.time+8), "deliberate reduction")
    x.send(poll, then: sample(8,other:7))
    x.send(poll, then: sample(8))
    verify(!x.radio.canStart(at:x.time+8) && !x.radio.busy, "asymmetric setting pending")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, at: x.time+8), "request")
    x.send(poll, then: sample(2))
    x.radio.cancelIntent()
    x.send(poll, then: sample(2))
    verify(!x.radio.canStop, "queued start survived wrist down")
}
do {
    var x = Rig()
    x.beginSet()
    x.send(poll)
    x.radio.stop(at: x.time+26)
    x.radio.receive(sample(2), at: x.time+28)
    x.send(stop, then: sample(2))
    x.radio.receive(startAck, at: x.time+12)
    verify(x.radio.next(at: x.time+910, writable:true) == nil && x.radio.failed && x.radio.uncertain, "late idle or non-Stop ACK accepted")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at: x.time+6)
    x.send(stop, then: ack)
    x.send(poll, then: sample(2))
    x.send(poll, then: sample(2))
    verify(!x.radio.canStart(at:x.time+8) && x.radio.settling, "Stop bypassed review")
}
do {
    var x = Rig()
    x.begin()
    verify(!x.radio.configure(kg: 76, at: x.time+6), "unsupported load")
    verify(!x.radio.configure(kg: 1, at: x.time+6), "below minimum")
    verify(x.radio.configure(kg: 8, at: x.time+6), "load request")
    x.send(poll, then: sample(2))
    x.send(wire("f50a00050600501d44fa"), then: configAck(6))
    x.send(poll, then: sample(8))
    x.send(poll, then: sample(8))
    verify(!x.radio.start(kg: 7, at:x.time+7), "start wrong load")
    verify(x.radio.start(kg: 8, at:x.time+8), "set request")
    x.send(poll, then: sample(8))
    x.send(start, then:startAck)
    x.send(poll, then: sample(8,4,10,9))
    verify(x.radio.reps == 9 && x.radio.provisionalReps, "asymmetry")
    verify(x.radio.reviewOnDisconnect == nil, "still running")
    x.radio.stop(at:x.time+8)
    x.send(stop, then: ack)
    x.send(poll, then:sample(8,2,10,9))
    x.send(poll, then:sample(8,2,10,9))
    verify(x.radio.completed == nil && x.radio.settling, "early completion")
    let early = x.radio.reviewOnDisconnect
    verify(early?.kg == 8 && early?.reps == 9 && early?.provisionalReps == true, "background during late counters")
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
    verify(x.radio.canConfigure(at:x.time+9) && x.radio.canStart(at:x.time+9) && !x.radio.canStop, "28 kg observation only")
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
    verify(x.radio.start(kg: 2, at:x.time+6), "request while polling")
    x.radio.receive(sample(2), at: x.time+30)
    // A response to a pre-tap poll cannot authorize a write.
    x.send(poll, then: sample(2, mode:8))
    x.send(poll, then: sample(2))
    verify(!x.radio.canStop && !x.radio.canStart(at:x.time+8), "mismatched mode accepted")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, at:x.time+6), "stale request")
    x.send(poll, then: sample(2))
    verify(x.radio.next(at:x.time+300, writable:false) == nil, "blocked GATT accepted")
    // The session is still reading, but the 1400ms grant has expired.
    x.send(poll, then:sample(2), delta:1110)
    verify(!x.radio.canStop && !x.radio.busy, "late write retained")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, at:x.time+6), "preempt")
    x.send(poll, then:sample(2))
    x.radio.stop(at:x.time+9)
    x.send(poll, then:sample(2))
    verify(!x.radio.ownsResistance, "Stop before write must preempt")
}
do {
    var x = Rig()
    x.beginSet()
    x.send(poll)
    // A timed-out poll mandates a Stop, never a second indistinguishable poll.
    x.send(stop, then:ack, delta:901)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(x.radio.failed && !x.radio.canStart(at:x.time+8), "stream loss must invalidate")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2,at:x.time+8), "set activation")
    x.send(poll, then:sample(2))
    x.send(start, then:startAck)
    for _ in 0..<8 { x.send(poll, then:sample(2)) }
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "missing ramp confirmation")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2, at:x.time+8), "full set")
    x.send(poll, then:sample(2))
    x.send(start, then:startAck)
    x.send(poll, then:sample(2,4,1,1))
    x.send(poll, then:sample(2,4,2,2,other:4))
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(x.radio.failed && x.radio.completed == nil, "changed load must abort")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2, at:x.time+8), "full set timeout")
    x.send(poll, then:sample(2))
    x.send(start, then:startAck)
    for _ in 0..<599 { x.send(poll, then:sample(2,4,1,1)) }
    x.send(stop, then:ack)
    x.send(poll, then:sample(2))
    x.send(poll, then:sample(2))
    verify(!x.radio.canStop && !x.radio.running, "180 s deadline")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2,at:x.time+6), "blocked writer")
    x.send(poll,then:sample(2))
    verify(x.radio.next(at:x.time+300, writable:false)==nil, "blocked writer emitted")
    let resumed = x.radio.next(at:x.time+1201, writable:true)
    verify(resumed != start && x.radio.failed, "writer resurrected after timeout")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2,at:x.time+6), "delayed start")
    x.send(poll,then:sample(2))
    x.send(start, then:startAck)
    x.radio.stop(at:x.time+10)
    x.send(stop,then:ack)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(!x.radio.canStop && x.radio.completed == nil && !x.radio.settling, "early Stop logged a set")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at:x.time+6)
    x.send(stop,then:ack)
    x.send(poll,then:sample(2,other:3))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "mismatched release")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at:x.time+6)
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
    x.begin()
    verify(x.radio.start(kg:2,at:x.time+6), "interruption control")
    x.send(poll,then:sample(2))
    x.send(start, then:startAck)
    x.send(poll,then:sample(2,4,1,1))
    // A timer suspended across a long sleep must write only a Stop when it wakes.
    x.send(stop,then:ack,delta:200000)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "stale after suspension")
}
do {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg:2,at:x.time+6), "ramp")
    x.send(poll,then:sample(2))
    x.send(start, then:startAck)
    x.send(poll,then:sample(2,3))
    verify(!x.radio.running && x.radio.canStop, "transitional phase is not running")
    x.send(poll,then:sample(2,4,1,1))
    verify(x.radio.running && x.radio.reps == 1, "lost pre-ramp counter baseline")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at:x.time+10)
    verify(x.radio.next(at:x.time+11,writable:true)==nil, "release must observe pacing")
    // The OS sleeps before the first Stop can be sent on this connection.
    x.send(stop,then:ack,delta:4500)
    x.send(poll,then:sample(2))
    x.send(poll,then:sample(2))
    verify(x.radio.failed && x.radio.uncertain && !x.radio.canStart(at:x.time+8), "suspended release authorized a start")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at:x.time+10)
    verify(x.radio.next(at:x.time+300,writable:false)==nil, "backpressure ignored")
    x.send(stop,delta:2000)
    verify(x.radio.next(at:x.time+1000,writable:true)==nil && x.radio.failed && x.radio.uncertain,
           "repeated a delivered Stop after ACK timeout")
}
do {
    var x = Rig()
    x.beginSet()
    x.radio.stop(at:x.time+10)
    verify(x.radio.next(at:x.time+300,writable:false)==nil, "backpressure ignored")
    verify(x.radio.next(at:x.time+910,writable:false)==nil && x.radio.failed && x.radio.uncertain,
           "held a blocked release indefinitely")
    verify(x.radio.next(at:x.time+911,writable:true)==nil, "replayed after terminal failure")
}
// P1 Max v6 telemetry. These inputs model the two halves of a rep,
// the phase/load release ramp, and delayed cumulative counter reports.
func travel(_ left: Int, _ right: Int, _ extensionL: Int, _ extensionR: Int,
            load: Int = 49, velocity: Int = 0, power: Int = 0, phase: UInt8 = 4) -> Data {
    var packet = Array(P1Wire.decode(sample(2,phase,left,right))![3..<37])
    for (offset, n) in [(15,load),(17,load),(25,extensionL),(27,extensionR),
                        (29,velocity),(31,velocity),(33,power),(35,power)] {
        packet[offset-3] = UInt8(truncatingIfNeeded: n >> 8)
        packet[offset-2] = UInt8(truncatingIfNeeded: n)
    }
    return P1Wire.frame(packet)
}
// Phase 2/2 and an idle motor load can coexist with handles in motion.
// Keep configuration available, but never remember a Start across motion.
func releasedHandles(_ leftRate: Int, _ rightRate: Int, rightPhase: UInt8 = 2) -> Data {
    var packet = Array(P1Wire.decode(travel(0,0,380,405,phase:2))![3..<37])
    packet[6-3] = rightPhase
    for (offset, rate) in [(29,leftRate),(31,rightRate)] {
        packet[offset-3] = UInt8(truncatingIfNeeded: rate >> 8)
        packet[offset-2] = UInt8(truncatingIfNeeded: rate)
    }
    return P1Wire.frame(packet)
}
let still = releasedHandles(0,0)
for (left,right) in [(17,0),(-17,0),(0,17),(0,-17),(-32768,32767)] {
    let moving = releasedHandles(left,right)
    var x = Rig()
    x.begin(moving)
    verify(x.radio.canConfigure(kg:8,at:x.time+8), "unloaded configuration suppressed")
    verify(!x.radio.canStart(at:x.time+8) && !x.radio.start(kg:2,at:x.time+8), "moving cable allowed start")
    x.send(poll,then:still)
    x.send(poll,then:still)
    verify(x.radio.start(kg:2,at:x.time+8), "stationary extended cables")
    x.send(poll,then:moving)
    verify(!x.radio.canStop && !x.radio.canStart(at:x.time+8), "motion retained pending hold")
    x.send(poll,then:still)
    x.send(poll,then:still)
    verify(x.radio.canStart(at:x.time+8) && !x.radio.canStop, "automatic replay on rest")
    verify(x.radio.start(kg:2,at:x.time+8), "fresh hold after motion")
    x.send(poll,then:still)
    x.send(start,then:startAck)
}
for rest in [releasedHandles(-16,16),releasedHandles(16,-16)] {
    var x = Rig()
    x.begin(rest)
    verify(x.radio.start(kg:2,at:x.time+8), "rest band rejected")
    x.send(poll,then:rest)
    x.send(start,then:startAck)
}
for transition in [releasedHandles(0,0,rightPhase:4),sample(2,lastLoad:200)] {
    var x = Rig()
    x.begin(still)
    verify(x.radio.start(kg:2,at:x.time+8), "start before changed state")
    x.send(poll,then:transition)
    verify(!x.radio.canStop && !x.radio.canStart(at:x.time+8), "asymmetric activity accepted")
    x.send(poll,then:still)
    x.send(poll,then:still)
    verify(!x.radio.ownsResistance && !x.radio.busy, "asymmetric state replay")
}

func fullSet() -> Rig {
    var x = Rig()
    x.begin()
    verify(x.radio.start(kg: 2, at: x.time+8), "full set from fresh idle")
    x.send(poll, then: sample(2))
    x.send(start, then:startAck)
    return x
}
do {
    var x = fullSet()
    // A long setup with no rep and empty cables cannot imply the end.
    for _ in 0..<120 { x.send(poll,then:travel(0,0,0,0)) }
    x.send(poll,then:travel(0,0,350,510))
    x.send(poll,then:travel(1,0,240,280))
    verify(x.radio.reps == 0 && x.radio.provisionalReps,"one side got ahead")
    x.send(poll,then:travel(1,1,220,220))
    verify(x.radio.reps == 1 && !x.radio.provisionalReps,"symmetric live rep")
    x.send(poll,then:travel(1,2,400,400))
    verify(x.radio.reps == 1 && x.radio.provisionalReps,"previous rep disappeared")
    x.send(poll,then:travel(2,2,0,0))
    for _ in 0..<86 { x.send(poll,then:travel(2,2,2,5)) }
    verify(x.radio.ownsResistance && !x.radio.busy, "inter-set pause released load")
    x.send(poll,then:travel(2,2,401,386))
    x.send(poll,then:travel(3,3,200,220))
    for _ in 0..<100 { x.send(poll,then:travel(3,3,3,4,velocity:-2)) }
    verify(x.radio.running, "returned cables require continuous dwell")
    x.send(poll,then:travel(3,3,2,5))
    x.send(stop,then:ack)
    x.send(poll,then:sample(2,2,3,3))
    x.send(poll,then:sample(2,2,3,3))
    verify(!x.radio.ownsResistance && x.radio.settling, "park release readback")
    for _ in 0..<22 { x.send(poll,then:sample(2,2,3,3)) }
    verify(x.radio.completed?.reps == 3 && x.radio.completed?.provisionalReps == false, "park review")
}
for held in [travel(2,2,0,80),travel(2,2,81,0),travel(2,2,0,0,load:199),
             travel(2,2,0,0,velocity:-100),travel(2,2,0,0,power:12),travel(2,1,0,0)] {
    var x = fullSet()
    x.send(poll,then:travel(0,0,310,250))
    for _ in 0..<115 { x.send(poll,then:held) }
    verify(x.radio.running && !x.radio.busy, "false release while held, moving or uneven")
}
do {
    var x = fullSet()
    x.send(poll,then:travel(0,0,310,250))
    for i in 1...700 {
        x.send(poll,then:travel(i/40,i/40,280,302))
    }
    verify(x.radio.running && x.radio.reps == 17,"progressing set ended at fixed deadline")
    // Physical Stop: both phases lead the unloaded readings by one poll.
    x.send(poll,then:travel(17,17,0,0,load:199,phase:2))
    verify(x.radio.canStop && !x.radio.idle, "phase alone finished set")
    x.send(poll,then:sample(2,2,17,17))
    verify(x.radio.canStop,"single idle released ownership")
    x.send(poll,then:sample(2,2,17,17))
    verify(!x.radio.canStop && x.radio.settling && x.radio.reviewOnDisconnect?.reps == 17 &&
           x.radio.reviewOnDisconnect?.provisionalReps == true, "panel Stop did not preserve reps")
    for _ in 0..<22 { x.send(poll,then:sample(2,2,18,18)) }
    verify(x.radio.completed?.reps == 18,"missed late count")
}
do {
    var x = fullSet()
    x.send(poll,then:travel(0,0,350,350))
    for _ in 0..<9 { x.send(poll,then:travel(1,1,30,30,load:199,phase:2)) }
    x.send(stop,then:ack)
    x.send(poll,then:sample(2,2,1,1))
    x.send(poll,then:sample(2,2,1,1))
    verify(x.radio.failed && x.radio.uncertain,"unconfirmed panel stop granted release")
}
do {
    var x = Rig()
    x.begin(sample(4,2,139,183))
    x.send(poll,then:sample(4,4,139,183))
    for _ in 0..<16 { x.send(poll,then:sample(4,2,140,184)) }
    x.send(poll,then:sample(4,2,141,185))
    // Start again before six seconds, as in the captured 3×2.
    x.send(poll,then:sample(4,4,142,186))
    verify(x.radio.reps == 1 && x.radio.completed?.reps == 2 &&
           x.radio.completed?.provisionalReps == true, "lost either set in rapid repeat")
    x.send(poll,then:sample(4,4,143,187))
    for _ in 0..<23 { x.send(poll,then:sample(4,2,143,187)) }
    let queue = x.radio.reviewsOnDisconnect
    verify(queue.count == 2 && queue.map(\.reps) == [2,2], "review order on disconnect")
    x.radio.consume(id:queue[1].id)
    verify(x.radio.completed == queue[0], "out-of-order consumption")
    x.radio.consume(id:queue[0].id)
    verify(x.radio.completed == queue[1] && !queue[1].provisionalReps,"next review not exposed")
}
do {
    var x = Rig()
    x.begin(sample(2))
    x.send(poll,then:travel(0,0,500,0))
    x.send(poll,then:travel(4,0,0,0))
    verify(x.radio.reps == 4 && x.radio.provisionalReps,"unilateral live count")
    for _ in 0..<23 { x.send(poll,then:sample(2,2,4,0)) }
    verify(x.radio.completed?.reps == 4 && x.radio.completed?.provisionalReps == true, "unilateral must be confirmed")
}
print("OK (\(assertions) checks, watchOS radio state machine, no Bluetooth)")
SWIFT
}
if [[ "${1:-}" == "--emit-swift" ]]; then
    generate
else
    generate | swift -swift-version 5 -
fi
