package com.ashraf.novelstudio

/**
 * Catalog-based Next/Prev for JS/SPA readers (fanqie and similar), modelled on
 * the WebNovel catalog path: instead of hunting for a Next button, open the
 * site's chapter catalog (目录 drawer / chapter list), find the current
 * chapter's entry, and take exactly the next entry.
 *
 * The script is stateless and returns one of:
 *   "href:<url>"  adjacent entry found; load this URL
 *   "clicked"     adjacent entry had no href (SPA item); it was clicked
 *   "opened"      catalog button was clicked; call again after a short wait
 *   "scroll"      catalog was scrolled toward the current chapter (long /
 *                 virtualised list); call again after a short wait
 *   "edge"        current chapter is the last/first catalog entry
 *   "none"        no usable catalog here; caller falls back to button search
 *
 * Current-chapter identification, in order: entry href == current URL,
 * highlighted/active entry, entry title == current title, entry chapter
 * number == current number. A candidate whose chapter number is not exactly
 * current +/- 1 is rejected ("none") so a gap can never skip a chapter.
 * Long catalogs are never fully loaded: if the current entry is outside the
 * rendered window, the catalog container is scrolled one step toward it and
 * the caller retries a bounded number of times.
 */
object CatalogNav {

    fun pickScript(dir: String, currentUrl: String, currentTitle: String, currentNumber: String): String {
        fun esc(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
        return TEMPLATE
            .replace("__DIR__", if (dir == "prev") "prev" else "next")
            .replace("__URL__", esc(currentUrl))
            .replace("__TITLE__", esc(currentTitle))
            .replace("__NUMBER__", esc(currentNumber))
    }

    private const val TEMPLATE = """
(function(){
  var dir='__DIR__', curUrl='__URL__', curTitle='__TITLE__', curNumber='__NUMBER__';
  var delta=(dir==='next')?1:-1;
  var norm=function(s){return (s||'').replace(/\s+/g,' ').trim().toLowerCase();};
  var pathOf=function(u){try{return new URL(u,location.href).pathname.replace(/\/+$/,'');}catch(e){return String(u||'').split('?')[0].split('#')[0].replace(/\/+$/,'');}};
  var hostOf=function(u){try{return new URL(u,location.href).hostname.toLowerCase();}catch(e){return '';}};
  var cnNum=function(s){
    var map={'零':0,'一':1,'二':2,'两':2,'三':3,'四':4,'五':5,'六':6,'七':7,'八':8,'九':9};
    var unit={'十':10,'百':100,'千':1000,'万':10000};
    var total=0,section=0,num=0,seen=false;
    for(var i=0;i<s.length;i++){
      var c=s[i];
      if(map[c]!==undefined){num=map[c];seen=true;}
      else if(unit[c]){var u=unit[c];if(u===10000){section=(section+num)*u;total+=section;section=0;}else{section+=(num||1)*u;}num=0;seen=true;}
      else return null;
    }
    return seen?total+section+num:null;
  };
  var chapterNum=function(text){
    var t=String(text||'');
    var m=t.match(/第\s*(\d+)\s*[章话話回节節篇]/)||t.match(/chapter\s*(\d+)/i)||t.match(/^\s*(\d+)\s*[.、:：\-]/);
    if(m)return parseInt(m[1],10);
    m=t.match(/第\s*([零一二两三四五六七八九十百千万]+)\s*[章话話回节節篇]/);
    if(m)return cnNum(m[1]);
    return null;
  };
  var curNum=chapterNum(curTitle);
  if(curNum===null&&curNumber){var n=parseInt(curNumber,10);if(!isNaN(n))curNum=n;}
  var curPath=pathOf(curUrl||location.href);
  var curTitleNorm=norm(curTitle).replace(/^chapter\s*\d+\s*[-.:]?\s*/i,'').replace(/^第\s*\d+\s*[章话話回节節篇]\s*/,'');
  var inCatalog=function(e){
    var n=e;
    for(var i=0;i<6&&n;i++){
      var s=((n.className&&typeof n.className==='string')?n.className:'')+' '+(n.id||'');
      if(/catalog|directory|chapter[-_]?list|toc|drawer|mulu/i.test(s))return true;
      n=n.parentElement||n.parentNode;
    }
    return false;
  };
  var isActive=function(e){
    var s=((e.className&&typeof e.className==='string')?e.className:'');
    if(/(^|[\s_-])(active|current|selected|reading|on)([\s_-]|$)/i.test(s))return true;
    try{return e.getAttribute&&e.getAttribute('aria-current')!==null&&e.getAttribute('aria-current')!=='false';}catch(x){return false;}
  };
  var nodes=[].slice.call(document.querySelectorAll('a[href], li, [class*="chapter"], [class*="catalog"], [class*="directory"]'));
  var seenEl=[];
  var entries=[];
  for(var i=0;i<nodes.length;i++){
    var e=nodes[i];
    if(seenEl.indexOf(e)>=0)continue;
    seenEl.push(e);
    var text=norm(e.innerText||e.textContent||'');
    if(!text||text.length>90)continue;
    var href='';
    try{href=e.href||(e.getAttribute&&e.getAttribute('href'))||'';}catch(x){}
    if(href){
      if(hostOf(href)&&hostOf(href)!==location.hostname.toLowerCase())continue;
      var p=pathOf(href);
      if(!p||/\/(catalog|index|list)\/?$/i.test(p))continue;
    }
    var num=chapterNum(text);
    var catalog=inCatalog(e);
    // An entry must look like a chapter: numbered, inside a catalog, or a
    // reader/chapter link. Plain nav links are not catalog entries.
    var readerLink=href&&/\/(reader|chapter|read|book)\//i.test(pathOf(href));
    if(num===null&&!catalog&&!readerLink)continue;
    if(num===null&&!href)continue;
    entries.push({el:e,text:text,href:href,path:href?pathOf(href):'',num:num,catalog:catalog,active:isActive(e)});
  }
  // Prefer entries inside a catalog container; otherwise take the largest
  // group of links sharing one href shape (e.g. /reader/<id> on fanqie).
  var inCat=entries.filter(function(x){return x.catalog;});
  var group=null;
  if(inCat.length>=3){group=inCat;}
  else{
    var byShape={};
    entries.forEach(function(x){
      if(!x.path)return;
      var shape=x.path.replace(/\/[^\/]*$/,'/*');
      (byShape[shape]=byShape[shape]||[]).push(x);
    });
    for(var k in byShape){if(!group||byShape[k].length>group.length)group=byShape[k];}
    if(!group||group.length<3)group=null;
  }
  if(!group){
    // No catalog rendered yet: open it (目录 / 章节列表 / Catalog / Contents).
    var btns=[].slice.call(document.querySelectorAll('a, button, div, span, li'));
    for(var b=0;b<btns.length;b++){
      var bt=norm(btns[b].innerText||btns[b].textContent||'');
      if(/^(目录|章节列表|章节|目次|목록|catalog|contents|chapters|table of contents)$/.test(bt)){
        try{btns[b].click();return 'opened';}catch(x){}
      }
    }
    return 'none';
  }
  // Dedupe by href, then by text+number, keeping DOM order.
  var dedup=[],keys={};
  group.forEach(function(x){
    var key=x.path||('t:'+x.text);
    if(keys[key])return;
    keys[key]=true;
    dedup.push(x);
  });
  group=dedup;
  // Descending catalogs (newest first) flip the DOM direction.
  var nums=group.filter(function(x){return x.num!==null;});
  var descending=false;
  if(nums.length>=3){
    var down=0,up=0;
    for(var q=1;q<nums.length;q++){if(nums[q].num<nums[q-1].num)down++;else if(nums[q].num>nums[q-1].num)up++;}
    descending=down>up;
  }
  var step=descending?-delta:delta;
  var idx=-1;
  for(var a=0;a<group.length&&idx<0;a++)if(group[a].path&&group[a].path===curPath)idx=a;
  for(var c=0;c<group.length&&idx<0;c++)if(group[c].active)idx=c;
  if(idx<0&&curTitleNorm){
    for(var t2=0;t2<group.length;t2++){
      var et=group[t2].text.replace(/^chapter\s*\d+\s*[-.:]?\s*/i,'').replace(/^第\s*\d+\s*[章话話回节節篇]\s*/,'');
      if(et&&et===curTitleNorm){idx=t2;break;}
    }
  }
  if(idx<0&&curNum!==null){
    for(var m2=0;m2<group.length;m2++)if(group[m2].num===curNum){idx=m2;break;}
  }
  var scrollToward=function(toEnd,allowIntoView){
    var el=group[toEnd?group.length-1:0].el;
    try{
      var n=el;
      for(var i2=0;i2<6&&n;i2++){
        if(n.scrollHeight&&n.clientHeight&&n.scrollHeight>n.clientHeight+40){
          var target=toEnd?n.scrollHeight:0;
          if(Math.abs((n.scrollTop||0)-target)<4)return false;
          n.scrollTop=target;
          return true;
        }
        n=n.parentElement||n.parentNode;
      }
      if(allowIntoView&&el.scrollIntoView){el.scrollIntoView();return true;}
    }catch(x){}
    return false;
  };
  if(idx<0){
    // Current chapter is outside the rendered window of a long catalog:
    // scroll one step toward it instead of loading the whole list.
    if(curNum!==null&&nums.length){
      var minN=Math.min.apply(null,nums.map(function(x){return x.num;}));
      var maxN=Math.max.apply(null,nums.map(function(x){return x.num;}));
      if(curNum>maxN&&scrollToward(!descending,true))return 'scroll';
      if(curNum<minN&&scrollToward(descending,true))return 'scroll';
    }
    return 'none';
  }
  var curEntryNum=group[idx].num!==null?group[idx].num:curNum;
  var nextIdx=idx+step;
  if(nextIdx<0||nextIdx>=group.length){
    // Maybe more entries load on scroll (virtualised catalog).
    if(scrollToward(step>0,false))return 'scroll';
    return 'edge';
  }
  var nxt=group[nextIdx];
  // Never skip: a numbered neighbour must be exactly one chapter away.
  if(curEntryNum!==null&&nxt.num!==null&&nxt.num!==curEntryNum+delta)return 'none';
  if(nxt.href)return 'href:'+nxt.href;
  try{nxt.el.click();return 'clicked';}catch(x){return 'none';}
})()
"""
}
