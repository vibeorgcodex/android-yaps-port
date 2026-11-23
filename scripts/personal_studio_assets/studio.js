'use strict';
const byId = id => document.getElementById(id);
function el(tag, cls, text) {
  const n = document.createElement(tag);
  if (cls) n.className = cls;
  if (text !== undefined) n.textContent = text;
  return n;
}
function button(text, fn, cls='secondary') {
  const b = el('button', cls, text); b.type = 'button'; b.addEventListener('click', fn); return b;
}
const kinds = {movie:'Фильм', series:'Сериал', episode:'Эпизод', video:'Видео', 'ott-title':'Кино',
  book:'Книга', audiobook:'Аудиокнига', track:'Трек', album:'Альбом', artist:'Исполнитель', playlist:'Плейлист', station:'Станция'};
const provider = {books:'bookmate',audiobooks:'bookmate',music:'music',cinema:'kinopoisk'};
let initialized=false, state, tab='catalog', service='', stamp='', pageLimit=5, dirtyRoles={}, renderId=0, running=false;
const transport = async (url, options) => {
  const response = await fetch(url, options);
  if (response.status === 204) return {};
  const result = await response.json();
  if (!response.ok) throw Error(result.error || 'Не удалось выполнить запрос.');
  return result;
};
function status(text, error=false) {
  const view = byId('notice'); view.textContent=text; view.hidden=!text; view.className=error?'error':'';
}
function info(title, message) {
  const v=el('section','placeholder'); v.append(el('h2','',title),el('p','',message)); return v;
}
function displayBytes(num) {
  if (num >= 1000000) return (num/1000000).toLocaleString('ru',{maximumFractionDigits:1})+' МБ';
  if (num >= 1000) return (num/1000).toLocaleString('ru',{maximumFractionDigits:1})+' КБ';
  return num+' Б';
}
function sourceStatus(key, s) {
  const catalog=state.catalog;
  if (catalog) {
    const missing=Object.values(catalog.missing[provider[key]||key]||{}).reduce((a,b)=>a+b,0);
    if(missing) return ['Пропущено файлов · '+missing,'wait'];
    const rows=catalog.shelves.filter(row=>row.service===key);
    if (rows.length) return [rows.some(row=>row.count>0)?'Загружено':'Пустая выдача','ok'];
    if ((catalog.sources||[]).includes(provider[key])) return ['Полок нет','ok'];
    if (s.state==='snapshot') return ['Нет данных в пакете',''];
  }
  return {file:['Найдена выгрузка','wait'],configured:['Подключён экспорт','wait'],snapshot:['Есть переносимый пакет','wait'],
    absent:['Нужна выгрузка','']}[s.state];
}
function sources() {
  const region=byId('sources'); region.replaceChildren();
  for (const [key,s] of Object.entries(state.sources)) {
    const [title, tone]=sourceStatus(key,s), row=el('div','source'), name=el('div');
    name.append(document.createTextNode(s.label),el('span','',title)); row.append(el('i','dot '+tone),name); region.append(row);
  }
}
async function update(force=false) {
  const prior=state?.phase; state=await transport('/api/state'); if(prior==='roles' && state.phase==='ready')dirtyRoles={}; sources();
  if(!initialized){byId('enrich').checked=state.enrichmentDefaults.enabled;byId('budget').value=state.enrichmentDefaults.budget;initialized=true;}
  byId('enrichment').hidden=state.portableInput;
  byId('budget-row').hidden=!byId('enrich').checked;
  byId('enrich').disabled=state.busy||state.portableInput;byId('budget').disabled=state.busy||state.portableInput||!byId('enrich').checked;
  const field=byId('uid');
  if (!field.value && state.uid) field.value=state.uid;
  field.disabled=state.busy; byId('prepare').disabled=state.busy; byId('partial').disabled=state.busy;
  const phase={prepare:'Получаем и проверяем выгрузки…',roles:'Обновляем главную…',build:'Собираем и проверяем APK…'};
  status(state.error || phase[state.phase] || '',!!state.error);
  const marker=JSON.stringify([tab,state.uid,state.phase,state.catalog?.digest,state.files]);
  if(force || marker!==stamp){stamp=marker; await render();}
}
async function action(name, payload) {
  if(running || state?.busy) return;
  running=true;
  try {
    await transport('/api/'+name,{method:'POST',headers:{'Content-Type':'application/json'},body:JSON.stringify(payload)});
    await update(true);
  } catch(e){status(e.message,true);}
  finally{running=false;}
}
function metrics(c) {
  const block=el('div','metrics');
  for(const [amount,caption] of [[c.items,'Материалов'],[c.images,'С обложкой'],[c.playable,'С медиа']]){
    const m=el('div','metric');m.append(el('strong','',String(amount)),el('span','',caption));block.append(m);
  } return block;
}
function makeCard(item) {
  const square=['track','audiobook','playlist','album','station','artist'].includes(item.kind);
  const c=button('',()=>openDetail(item),'card'+(square?' square':''));
  if(item.image){const image=el('img');image.src=item.image;image.alt='';image.loading='lazy';c.append(image);}
  else c.append(el('span','art','Без обложки'));
  c.append(el('h4','',item.title),el('p','',item.subtitle||kinds[item.kind]||item.kind));return c;
}
async function fillRail(rail, query, offset, version) {
  try {
    const page=await transport('/api/shelf?'+new URLSearchParams({...query,offset:String(offset)}));
    if(version!==renderId || !rail.isConnected)return;
    rail.querySelector('.more')?.remove();
    page.items.forEach(item=>rail.append(makeCard(item)));
    const next=offset+page.items.length;
    if(next<page.total)rail.append(button('Ещё',()=>fillRail(rail,query,next,version),'secondary more'));
  } catch(e){status(e.message,true);}
}
function catalog(body, c, version) {
  body.append(metrics(c));
  const filters=el('div','filters');
  if(!service) service=c.shelves.find(row=>row.count)?.service || 'cinema';
  for(const [key,s] of Object.entries(state.sources)){
    const b=button(s.label,()=>{service=key;pageLimit=5;render();},'filter'+(service===key?' selected':''));
    b.setAttribute('aria-pressed',String(service===key)); filters.append(b);
  }
  body.append(filters);
  const rows=c.shelves.filter(x=>x.service===service);
  if(!rows.length) {
    const supplied=(c.sources||[]).includes(provider[service]);
    body.append(info(supplied?'Выгрузка без полок':'Источник не предоставил полки', supplied?
      'В этом каталоге нет рекомендаций для данного раздела.':
      'Добавьте исходную выгрузку в папку владельца и подготовьте каталог ещё раз.'));
  }
  for(const row of rows.slice(0,pageLimit)) {
    const section=el('section','shelf');section.append(el('h3','',row.title));body.append(section);
    if(!row.count){section.append(el('p','','Полка пуста в исходной выгрузке.'));continue;}
    const rail=el('div','rail');section.append(rail);fillRail(rail,{index:String(row.index)},0,version);
  }
  if(rows.length>pageLimit)body.append(button('Показать ещё полки',()=>{pageLimit+=5;render();}));
}
function openDetail(item){
  const dlg=byId('detail'), content=byId('detail-body');content.replaceChildren();
  if(item.image){const image=el('img');image.src=item.image;image.alt='';content.append(image);}
  content.append(el('h2','',item.title),el('p','',[kinds[item.kind]||item.kind,item.subtitle].filter(Boolean).join(' · ')));
  if(item.description)content.append(el('p','description',item.description));
  if(item.album)content.append(el('p','small','Альбом · '+item.album));
  const artset=el('div','artset');
  for(const [k,label] of [['backdrop','Кадр'],['logo','Логотип'],['portrait','Портрет исполнителя'],['cutout','Обтравка']]){
    if(!item[k])continue;
    const figure=el('figure'),image=el('img');image.src=item[k];image.alt=label;
    figure.append(image,el('figcaption','small',label));artset.append(figure);
  }
  if(artset.children.length)content.append(artset);
  if(item.media){
    if(item.kind==='book'){
      content.append(button('Открыть отрывок',async()=>{
        try{const resp=await fetch(item.media,{headers:{Range:'bytes=0-16383'}});
          if(!resp.ok)throw Error('Текст недоступен.');
          content.append(el('pre','',await resp.text()));
        }catch(e){status(e.message,true);}
      }));
    }else{
      const video=['movie','series','episode','video','ott-title'].includes(item.kind);
      const player=el(video?'video':'audio');player.controls=true;player.preload='metadata';player.src=item.media;
      content.append(player);
      if(item.preview===true)content.append(el('p','small','Аудиопревью'));
    }
  }else if(!item.childCount){content.append(el('p','small','В этом пакете доступна только карточка.'));}
  if(item.childCount){
    const heading=el('h3','','Состав · '+item.childCount), rail=el('div','rail');content.append(heading,rail);
    fillRail(rail,{child:item.key},0,renderId);
  }
  if(!dlg.open)dlg.showModal();
}
const reasons = {no_source:'Источник не предоставил эту полку.',source_empty:'Подтверждённый источник пуст.',
  no_source_candidates:'Нет подходящих материалов.',ambiguous_chart:'Выберите один чарт из выгрузки.',
  owner_omitted:'Скрыто по выбору владельца.',missing_catalog_metadata:'Часть ссылок не содержит данных о материале.'};
function preview(parent, key, c) {
  const current=c.previews[key];
  if(!current){parent.append(el('p','small',reasons[c.omissions[key]]||'Нет материалов.'));return;}
  const rail=el('div','rail');parent.append(rail);fillRail(rail,{index:String(current.index)},0,renderId);
}
function rawSelection(c, name) {
  const saved=c.roles[name];
  return Array.isArray(saved)?saved.filter(key=>typeof key==='string'):Array.isArray(saved?.shelves)?saved.shelves:[];
}
function home(body, c) {
  body.append(el('h2','','Полки на главной'));
  for(const [key,title] of [['mix','Микс'],['recently','Продолжить']]){
    const block=el('section','shelf'); block.append(el('h3','',title));body.append(block);preview(block,key,c);
  }
  for(const [name,title] of Object.entries(state.roleTitles)){
    const selected=dirtyRoles[name]??rawSelection(c,name);
    const field=el('section','role');field.append(el('h3','',title));body.append(field);
    const options=c.inventory.filter(s=>s.eligibleRoles.includes(name));
    const byKey=new Map(options.map(s=>[s.key,s]));
    const set=keys=>{dirtyRoles[name]=keys.filter(key=>byKey.has(key));render();};
    for(const [i,key] of selected.entries()){
      const row=el('div','picks'),nameLabel=byKey.get(key)?.title || (key.startsWith('events/')?'Избранное из истории сервиса':key);
      row.append(el('span','',nameLabel));
      if(i>0)row.append(button('↑',()=>{const picks=[...selected];[picks[i-1],picks[i]]=[picks[i],picks[i-1]];set(picks);},'pick'));
      row.append(button('Убрать',()=>set(selected.filter((_,j)=>j!==i)),'pick'));field.append(row);
    }
    const available=options.filter(s=>!selected.includes(s.key));
    if(available.length){
      const select=el('select');select.setAttribute('aria-label','Добавить полку · '+title);
      select.append(new Option(selected.length?'Добавить полку…':'Выберите полку…',''));
      available.forEach(s=>select.append(new Option(s.title+' · '+state.sources[s.service].label+' · '+s.count,s.key)));
      select.addEventListener('change',()=>{if(select.value)set(['cinemaTop','booksTop'].includes(name)?[select.value]:[...selected,select.value]);});field.append(select);
    }else if(!selected.length)field.append(el('p','small','Подходящих полок пока нет.'));
    if(!dirtyRoles[name])preview(field,name,c);
  }
  const save=button('Сохранить главную',()=>action('roles',{uid:c.owner||state.uid,digest:c.digest,roles:dirtyRoles}),'primary');
  save.disabled=state.busy||!Object.keys(dirtyRoles).length;const actions=el('div','actions');actions.append(save);body.append(actions);
}
function download(label,path){
  const a=el('a','download',label);a.href='/download/'+path;a.download='';return a;
}
function build(body,c){
  const panel=el('section','status-card');body.append(panel);
  panel.append(el('h2','',state.files.apk?'APK готов':'Каталог готов к сборке'),
      el('p','',c.items+' материалов · '+c.shelves.length+' полок · '+displayBytes(c.bytes)+' медиафайлов'));
  if(c.artwork){
    const a=c.artwork;
    const sizes=el('p','small','Изображения до и после сжатия · '+displayBytes(a.encoder_input_bytes)+' → '+displayBytes(a.encoder_output_bytes));
    sizes.title=a.encoder_input_bytes.toLocaleString('ru')+' Б → '+a.encoder_output_bytes.toLocaleString('ru')+' Б';
    panel.append(sizes);
  }else if(c.images)panel.append(el('p','small','Исходный размер изображений в этом пакете не записан.'));
  const actions=el('div','actions');
  if(state.files.apk)actions.append(download('Скачать APK','apk'));
  else{const go=button('Собрать APK',()=>action('build',{uid:state.uid,digest:c.digest}),'primary');go.disabled=state.busy;actions.append(go);}
  if(state.files.zip)actions.append(download('Скачать пакет','zip'));panel.append(actions);
  if(state.files.apk)panel.append(el('p','small','Размер APK · '+displayBytes(state.files.apk.size)),
      el('p','file','SHA-256 APK · '+state.files.apk.sha256));
  if(c.enrichment)panel.append(el('p','small','Запросов для метаданных · '+(c.enrichment.requests||0)));
  for(const [source,counts] of Object.entries(c.missing||{})){
    panel.append(el('p','small','Пропущенные файлы · '+source+' · '+Object.values(counts).reduce((a,b)=>a+b,0)));
  }
}
let lastDigest='';
async function render() {
  const body=byId('body');body.replaceChildren();const version=++renderId;
  for(const node of document.querySelectorAll('[data-view]'))node.classList.toggle('selected',node.dataset.view===tab);
  if(state?.catalog && byId('uid').value.trim()!==state.uid){
    body.append(info('Выбран другой аккаунт','Подготовьте каталог для введённого UID.'));return;
  }
  if(!state?.catalog){body.append(info('Каталог ещё не подготовлен','Введите UID владельца. После проверки здесь появятся полки и материалы из его выгрузок.'));return;}
  const c=state.catalog;
  if(lastDigest!==c.digest){dirtyRoles={};lastDigest=c.digest;}
  if(tab==='catalog')catalog(body,c,version);
  if(tab==='home')home(body,c);
  if(tab==='build')build(body,c);
}
byId('uid').addEventListener('input',()=>{if(state?.catalog)render();});
byId('enrich').addEventListener('change',()=>{
  byId('budget-row').hidden=!byId('enrich').checked;byId('budget').disabled=!byId('enrich').checked;
});
byId('account').addEventListener('submit',e=>{e.preventDefault();dirtyRoles={};service='';pageLimit=5;
  const args={uid:byId('uid').value.trim(),allowMissing:byId('partial').checked};
  if(!state.portableInput && byId('enrich').checked){args.enrichMetadata=true;args.enrichmentBudget=Number(byId('budget').value);}
  action('prepare',args);});
document.querySelectorAll('[data-view]').forEach(b=>b.addEventListener('click',()=>{tab=b.dataset.view;render();}));
byId('close').addEventListener('click',()=>byId('detail').close());
byId('detail').addEventListener('close',()=>byId('detail-body').replaceChildren());
(async()=>{
  try{
    const ticket=location.hash.slice(1);history.replaceState(null,'',location.pathname);
    if(ticket)await transport('/session',{method:'POST',headers:{Authorization:'Bearer '+ticket}});
    await update(true);
    window.setInterval(()=>{if(state?.busy)update().catch(e=>status(e.message,true));},900);
  }catch(e){status(e.message,true);byId('prepare').disabled=true;}
})();
