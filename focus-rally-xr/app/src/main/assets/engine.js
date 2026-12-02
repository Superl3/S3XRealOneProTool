/* Pure game state; no optical or clinical measurements. */
(function(root) {
  "use strict";
  const directions = ["right","down","left","up"];
  const SESSION = 120, ROUND = 7, REST = 20, MID = 60;
  function create(random=Math.random) {
    const s = {phase:"menu", elapsed:0, age:0, rest:0, score:0, hits:0, misses:0,
      wrong:0, lane:0, direction:"right", rested:false, flash:"", flashTime:0};
    const next = () => {
      s.age=0; s.lane=1-s.lane;
      s.direction=directions[Math.min(3,Math.floor(random()*4))];
    };
    const start=()=>{Object.assign(s,{phase:"play",elapsed:0,age:0,rest:0,score:0,hits:0,misses:0,wrong:0,lane:1,rested:false,flash:"",flashTime:0});next();};
    const stop=()=>{if(s.phase!=="menu")s.phase="done";};
    const pause=()=>{if(s.phase==="play"||s.phase==="rest"){s.previous=s.phase;s.phase="paused";}};
    const resume=()=>{if(s.phase==="paused")s.phase=s.previous||"play";};
    function advance(dt) {
      if(!Number.isFinite(dt)||dt<0) return;
      // Caller must pause on background/suspend; never jump on returning.
      dt=Math.min(dt,.1);
      if(s.phase==="rest"){s.rest=Math.max(0,s.rest-dt);if(s.rest===0)s.phase="restReady";return;}
      if(s.phase!=="play") return;
      s.elapsed=Math.min(SESSION,s.elapsed+dt);
      s.flashTime=Math.max(0,s.flashTime-dt);
      if(s.elapsed>=SESSION){stop();return;}
      if(!s.rested&&s.elapsed>=MID){s.rested=true;s.rest=REST;s.phase="rest";return;}
      s.age+=dt;
      if(s.age>=ROUND){s.misses++;s.flash="다음 표적";s.flashTime=.8;next();}
    }
    function answer(d) {
      if(s.phase!=="play" || !directions.includes(d))return false;
      if(d!==s.direction){s.wrong++;s.flash="편하게 다시 시도";s.flashTime=.7;return false;}
      s.hits++;s.score+=100;s.flash="+100";s.flashTime=.7;next();return true;
    }
    function continueRest(){if(s.phase==="restReady")s.phase="play";}
    function depth(){return 1-Math.min(1,s.age/ROUND);}
    return {s,start,stop,pause,resume,advance,answer,continueRest,depth};
  }
  const api={create,SESSION,ROUND,REST,MID,directions};
  if(typeof module!=="undefined"&&module.exports)module.exports=api;else root.FocusEngine=api;
})(typeof globalThis!=="undefined"?globalThis:this);
