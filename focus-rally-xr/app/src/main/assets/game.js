/* Canvas-based perspective game. Optional SBS; fixed optics are NOT refocused. */
"use strict";
const canvas=document.querySelector("canvas"), ctx=canvas.getContext("2d",{alpha:false});
const game=FocusEngine.create();
const W=1280,H=720;
const state={mode:"mono",scene:"menu",stereo:false,confirmed:false,buttons:[],last:0};
const colors={ink:"#e4f2ef",muted:"#a5bdc1",accent:"#7bdfca",base:"#0a1822",line:"#28454e"};
let rect={x:0,y:0,w:1,h:1};
function resize(){
  const d=Math.min(2,window.devicePixelRatio||1);
  canvas.width=Math.max(1,Math.round(innerWidth*d));canvas.height=Math.max(1,Math.round(innerHeight*d));
  const ratio=state.mode==="full"?32/9:16/9;
  const w=Math.min(canvas.width,canvas.height*ratio),h=w/ratio;
  rect={x:(canvas.width-w)/2,y:(canvas.height-h)/2,w,h};
}
addEventListener("resize",()=>{if(state.scene==="game"){game.pause();}resize();});
function text(str,x,y,size=30,color=colors.ink,align="center"){
  ctx.font=size+"px system-ui, sans-serif";ctx.fillStyle=color;ctx.textAlign=align;ctx.textBaseline="middle";ctx.fillText(str,x,y);
}
function line(x1,y1,x2,y2,color=colors.line,w=2){ctx.strokeStyle=color;ctx.lineWidth=w;ctx.beginPath();ctx.moveTo(x1,y1);ctx.lineTo(x2,y2);ctx.stroke();}
function ring(x,y,r,dir){
  const a=FocusEngine.directions.indexOf(dir)*Math.PI/2;
  ctx.strokeStyle="#dceee9";ctx.lineWidth=r*.32;ctx.lineCap="butt";
  ctx.beginPath();ctx.arc(x,y,r,a+Math.PI/6,a+Math.PI*2-Math.PI/6);ctx.stroke();
}
function button(label,x,y,w,h,action,selected=false){
  ctx.fillStyle=selected?"#26594f":"#132e3a";ctx.fillRect(x,y,w,h);ctx.strokeStyle=selected?colors.accent:"#345461";ctx.lineWidth=2;ctx.strokeRect(x,y,w,h);
  text(label,x+w/2,y+h/2,26);state.buttons.push({x,y,w,h,action});
}
function title(a,b){text(a,W/2,76,52,colors.accent);text(b,W/2,127,24,colors.muted);}
function setMode(mode){state.mode=mode;state.stereo=false;state.confirmed=false;state.scene=mode==="mono"?"menu":"calibration";resize();}
function menu(){
  title("FOCUS RALLY XR","시각 인지 랠리 · 연구에서 영감을 받은 게임");
  text("치료 또는 시력검사가 아닙니다. 광학 초점은 변하지 않습니다.",640,187,27);
  text("평소 교정 안경/렌즈를 사용하고 편하게 보이는 경우에만 플레이하세요.",640,228,24);
  text("시력이 새로 떨어졌다면 먼저 안과 진료를 받으세요.",640,265,25);
  text("통증·복시·두통·어지럼·흐림이 생기면 즉시 중단하세요.",640,303,25);
  button("2D 시작",390,350,500,72,()=>{state.mode="mono";resize();start();},true);
  button("Half SBS 설정",170,460,450,60,()=>setMode("half"));
  button("Full SBS 설정",660,460,450,60,()=>setMode("full"));
  text("앉은 상태에서 사용 · 화살표 / WASD / 화면 버튼",640,572,24,colors.muted);
  text("최대 2분, 중간 휴식 · 무리해서 작은 표적을 보지 마세요.",640,620,24,colors.muted);
}
function calibration(){
  title("SBS 출력 확인",state.mode==="half"?"Half SBS · 가로 압축 출력":"Full SBS · 32:9 출력");
  text("안경에서 동일한 SBS 모드를 수동 선택하세요.",640,185,28);
  text("Aura 직결 지원 여부는 실기 미검증입니다.",640,223,24,colors.muted);
  ring(640,315,48,"right");line(590,315,690,315,colors.accent,2);
  text("두 영상이 자연스럽게 하나로 보일 때만 진행",640,395,26);
  button("하나로 편안하게 보임",390,438,500,64,()=>{state.confirmed=true;state.scene="stereoChoice";},true);
  button("중단 / 2D 복귀",390,530,500,62,()=>setMode("mono"));
  text("두 개로 보이거나 불편하면 즉시 2D로 복귀",640,650,23,colors.muted);
}
function stereoChoice(eye){
  title("입체 효과 확인","고정 초점 장치용 작은 시차 · 선택 사항");
  ring(640+(state.stereo?eye*3:0),270,48,"up");
  text("입체 효과는 가상 깊이이며 초점 이동이 아닙니다.",640,352,26);
  button(state.stereo?"입체 효과 끄기":"작은 입체 효과 시험",390,398,500,60,()=>{state.stereo=!state.stereo;},state.stereo);
  button("편안하게 보임 · 시작",390,477,500,64,start,true);
  button("2D 복귀",390,558,500,56,()=>setMode("mono"));
  text("복시 또는 불편감이 있으면 입체 모드를 끄세요.",640,655,22,colors.muted);
}
function start(){if(state.mode!=="mono"&&!state.confirmed)return;game.start();state.scene="game";}
function landscape(){
  const g=ctx.createLinearGradient(0,0,0,H);g.addColorStop(0,"#101f2c");g.addColorStop(.62,"#18343e");g.addColorStop(1,"#0a1822");ctx.fillStyle=g;ctx.fillRect(0,0,W,H);
  // Stable low-detail horizon, no camera motion.
  ctx.fillStyle="#23424b";ctx.beginPath();ctx.moveTo(0,310);ctx.lineTo(140,235);ctx.lineTo(290,294);ctx.lineTo(460,216);ctx.lineTo(640,310);ctx.lineTo(845,240);ctx.lineTo(1030,305);ctx.lineTo(1280,210);ctx.lineTo(1280,380);ctx.lineTo(0,380);ctx.fill();
  line(0,380,W,380,"#36545a"); 
  for(const x of [160,430,850,1120])line(640,380,x,555,"#25434b",1);
}
function playing(eye){
  const s=game.s;landscape();
  text("FOCUS RALLY",45,38,27,colors.accent,"left");
  text("점수 "+s.score,1235,38,28,colors.ink,"right");
  text("남은 시간 "+Math.ceil(FocusEngine.SESSION-s.elapsed)+"초",640,38,26);
  ctx.fillStyle="#25434b";ctx.fillRect(420,66,440,6);
  ctx.fillStyle=colors.accent;ctx.fillRect(420,66,440*(1-s.elapsed/FocusEngine.SESSION),6);
  const d=game.depth();
  const center=s.lane===0?435:845;
  // Perspective cue: the same target grows as it approaches. No target is forced tiny.
  const r=47+24*(1-d),y=315+50*(1-d);
  const shift=state.stereo?eye*3*(1-d):0;
  const x=center+shift;
  ctx.strokeStyle="#527d80";ctx.lineWidth=2;ctx.beginPath();ctx.arc(x,y,r+24,0,Math.PI*2);ctx.stroke();
  ring(x,y,r,s.direction);
  text("고리가 열린 방향을 선택",640,469,30);
  if(s.flashTime>0)text(s.flash,640,510,24,colors.accent);
  const labels=[["↑","up"],["←","left"],["↓","down"],["→","right"]];
  labels.forEach((a,i)=>button(a[0],345+i*150,570,140,66,()=>game.answer(a[1])));
  button("중단",1060,635,160,55,()=>game.stop());
}
function phase(eye){
  const s=game.s;
  if(s.phase==="play")return playing(eye);
  if(s.phase==="rest"){
    // All pixels black except small controls. Optical see-through is manually configured.
    ctx.fillStyle="#000";ctx.fillRect(0,0,W,H);
    text("휴식 "+Math.ceil(s.rest)+"초",640,88,30,"#7b9197");
    text("안경을 벗거나 편하게 실제 먼 곳을 보세요.",640,130,24,"#7b9197");
    button("종료",550,600,180,54,()=>game.stop());return;
  }
  if(s.phase==="restReady"){
    title("휴식 완료","계속할 필요는 없습니다. 눈이 편안할 때만 선택하세요.");
    button("남은 게임 계속",390,300,500,72,()=>game.continueRest(),true);
    button("종료",390,400,500,72,()=>game.stop());return;
  }
  if(s.phase==="paused"){
    title("일시 정지","화면 전환 또는 포커스 상실 감지");
    button("계속",390,300,500,72,()=>game.resume(),true);
    button("종료",390,400,500,72,()=>game.stop());return;
  }
  title("랠리 종료","게임 점수는 시력이나 굴절도수가 아닙니다.");
  text(s.score+" 점",640,240,64,colors.accent);
  text("성공 "+s.hits+"  ·  지나간 표적 "+s.misses+"  ·  오답 "+s.wrong,640,323,30);
  text("기록은 현재 세션에만 표시됩니다.",640,389,25,colors.muted);
  text("안경을 벗고 휴식하세요.",640,449,28);
  button("메뉴로 돌아가기",390,530,500,65,()=>{state.scene="menu";setMode("mono");},true);
}
function drawEye(eye,x,w){
  state.buttons=[];
  ctx.save();ctx.translate(x,rect.y);ctx.scale(w/W,rect.h/H);
  ctx.fillStyle=colors.base;ctx.fillRect(0,0,W,H);
  if(state.scene==="menu")menu();
  else if(state.scene==="calibration")calibration();
  else if(state.scene==="stereoChoice")stereoChoice(eye);
  else phase(eye);
  ctx.restore();
}
function frame(now){
  const dt=state.last?(now-state.last)/1000:0;state.last=now;
  if(dt>.5)game.pause();
  if(state.scene==="game")game.advance(dt);
  ctx.fillStyle="#000";ctx.fillRect(0,0,canvas.width,canvas.height);
  if(state.mode==="mono")drawEye(0,rect.x,rect.w);
  else {drawEye(-1,rect.x,rect.w/2);drawEye(1,rect.x+rect.w/2,rect.w/2);}
  requestAnimationFrame(frame);
}
function hit(ev){
  const b=canvas.getBoundingClientRect();
  let x=(ev.clientX-b.left)*canvas.width/b.width-rect.x,y=(ev.clientY-b.top)*canvas.height/b.height-rect.y;
  if(x<0||x>=rect.w||y<0||y>=rect.h)return;
  const width=state.mode==="mono"?rect.w:rect.w/2;
  x=(x%width)/width*W;y=y/rect.h*H;
  const btn=state.buttons.find(a=>x>=a.x&&x<=a.x+a.w&&y>=a.y&&y<=a.y+a.h);
  if(btn)btn.action();
}
canvas.addEventListener("pointerup",hit);
window.focusInput=(key)=>{
  if(key==="stop"){
    if(state.scene==="game"&&game.s.phase!=="done"){game.stop();return;}
    setMode("mono");return;
  }
  if(state.scene!=="game")return;
  if(key==="action"){
    if(game.s.phase==="paused")game.resume();
    else if(game.s.phase==="restReady")game.continueRest();
    return;
  }
  game.answer(key);
};
window.focusPause=()=>{if(state.scene==="game")game.pause();};
document.addEventListener("visibilitychange",()=>{if(document.hidden)window.focusPause();});
window.addEventListener("blur",window.focusPause);
const keys={ArrowUp:"up",w:"up",ArrowLeft:"left",a:"left",ArrowDown:"down",s:"down",ArrowRight:"right",d:"right",Escape:"stop"," ":"action",Enter:"action"};
addEventListener("keydown",e=>{if(e.repeat)return;const key=keys[e.key];if(key){e.preventDefault();window.focusInput(key);}});
resize();requestAnimationFrame(frame);
