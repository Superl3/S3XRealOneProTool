const test=require("node:test"), assert=require("node:assert/strict");
const E=require("../app/src/main/assets/engine.js");
function tick(g,n){for(let i=0;i<n;i++)g.advance(.1);}
test("correct Landolt direction repels target and alternates lane",()=>{const g=E.create(()=>0);g.start();tick(g,20);const lane=g.s.lane;assert.equal(g.answer("right"),true);assert.equal(g.s.score,100);assert.equal(g.s.age,0);assert.notEqual(g.s.lane,lane);});
test("wrong answers do not increase score; target times out gently",()=>{const g=E.create(()=>0);g.start();assert.equal(g.answer("up"),false);assert.equal(g.s.wrong,1);tick(g,71);assert.equal(g.s.misses,1);assert.equal(g.s.score,0);});
test("rest after 60 seconds, explicit resume, maximum 120 active seconds",()=>{const g=E.create(()=>0);g.start();tick(g,601);assert.equal(g.s.phase,"rest");assert.equal(g.answer("right"),false);tick(g,201);assert.equal(g.s.phase,"restReady");tick(g,20);assert.equal(g.s.phase,"restReady");g.continueRest();tick(g,602);assert.equal(g.s.phase,"done");assert.equal(g.s.elapsed,120);});
test("pause freezes time; stop disables answers; start resets state",()=>{const g=E.create(()=>0);g.start();g.answer("right");g.pause();tick(g,100);assert.equal(g.s.elapsed,0);g.resume();tick(g,10);assert.ok(g.s.elapsed>0);g.stop();assert.equal(g.answer("right"),false);g.start();assert.equal(g.s.score,0);});
test("negative and nonfinite timing ignored; large timing clamped",()=>{const g=E.create();g.start();g.advance(-3);g.advance(Infinity);assert.equal(g.s.elapsed,0);g.advance(200);assert.equal(g.s.elapsed,.1);});
