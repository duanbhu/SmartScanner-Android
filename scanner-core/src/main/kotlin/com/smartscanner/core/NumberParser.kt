package com.smartscanner.core

object NumberParser {
    private const val phone="1[3-9][0-9](?:[ -]?[0-9]{4}){2}"
    private const val extensionWord="(?:车?[转专]|ext\\.?|分机|[$#*,，;；.。:：/／|｜·•~〜_-])"
    private const val extensionSeparator="(?:\\s*$extensionWord\\s*|[ \\t]+|(?=[0-9]))"
    private val expressions=java.util.concurrent.ConcurrentHashMap<String,Regex>()
    private fun regex(s:String)=expressions.getOrPut(s){Regex(s,RegexOption.IGNORE_CASE)}
    // Normalize before voting so OCR variations in the mask share one key.
    private fun privacyValue(prefix: String, tail: String): String {
        val visible = prefix.ifEmpty { "1" }
        return visible.padEnd(7, '*') + tail
    }
    // Live fallback only. Never concatenate OCR rows or reinterpret a complete number.
    internal fun recoveringPrivacy(input: ScanObservation): ScanObservation {
        if (input.sourceLines.size !in 1..64 || input.candidates.any { !it.kind.isCode }) return input
        val fields = input.fields.toMutableList()
        val candidates = input.candidates.toMutableList()
        for (line in input.sourceLines) {
            val raw = line.text
            val box = line.box
            if (raw.length > 128 || raw.none { it.isDigit() } || '\n' in raw || '\r' in raw ||
                input.clippedBoxes.any { box.x <= it.x && box.y <= it.y && box.right >= it.right && box.bottom >= it.bottom }) continue
            val match = regex("""^([^\d\r\n]*?)(1(?:[3-9][0-9]?)?)?([*＊xX×•·^_斗米关大美长女本水#$+][^\d\s]{1,5}[*＊xX×•·^_斗米关大美长女本水#$+])([0-9]{4})(?:[\s（(，,；;][^\d\r\n]*)?$""").matchEntire(raw) ?: continue
            val (before, prefix, body, tail) = match.destructured
            if (regex("""(?:[a-z]|地址|单号|金额|合计|实付)[：:\s]*$""").containsMatchIn(before) ||
                (prefix.isEmpty() && before.isNotEmpty() && before.last() !in " ：:\t")) continue
            val strong = body.any { it in "*＊xX×•·^" }
            val glyphs = body.filter { it in "斗米关大美长女本水" }
            if (strong) {
                if (!body.all { it in "*＊xX×•·^_斗米关大美长女本水#$+" }) continue
            } else {
                // A dense, repeated mask may contain one interior OCR substitution.
                val minimum = if (prefix.isEmpty()) 5 else 4
                if (glyphs.length < minimum || glyphs.length <= glyphs.toSet().size ||
                    body.length - glyphs.length > 1 || !body.all { it.isLetter() }) continue
            }
            if (fields.any { it.anchor != box && it.box.x <= box.x && it.box.y <= box.y &&
                    it.box.right >= box.right && it.box.bottom >= box.bottom }) continue
            val indices = fields.indices.filter { fields[it].anchor == box }
            if (indices.size > 1) continue
            if (indices.isNotEmpty()) {
                val old = fields[indices.first()]
                if (old.candidates.isNotEmpty() || (old.risks.isNotEmpty() && old.risks != setOf(FieldRisk.privacy)) ||
                    (old.baseHint.isNotEmpty() && old.baseHint != prefix && old.baseHint != prefix + tail)) continue
                fields.removeAt(indices.first())
            }
            val scores = raw.indices.filter { raw[it].isDigit() }.mapNotNull { line.characterConfidences.getOrNull(it) }
            val score = if (scores.size == prefix.length + 4) minOf(line.confidence, scores.average()) else line.confidence
            val candidate = ScanCandidate(ScanKind.privacy, privacyValue(prefix, tail), score, false, box)
            fields.add(ScanField(box, box, listOf(candidate), baseHint = prefix, privacyOnly = true).also {
                it.recoveredMask = !strong
            })
            candidates.add(candidate)
        }
        if (candidates.size == input.candidates.size) return input
        return input.copy(fields = fields, candidates = candidates).also {
            it.layoutMetrics = input.layoutMetrics + mapOf("layoutCandidateCount" to candidates.count { c -> !c.kind.isCode }.toDouble(),
                "targetCount" to fields.size.toDouble(), "layoutReasonCode" to 0.0)
        }
    }
    private fun lexicalExtract(lines:List<ScanLine>,lineBreaks:Boolean=false):ScanObservation {
        val candidates=mutableListOf<ScanCandidate>();val hints=mutableSetOf<String>()
        fun parse(line:ScanLine,merged:Boolean) {
            var text=line.text.replace('－','-').replace('　',' ')
            val original=text
            text=Regex("[0-9OoIlBS]{11,15}").replace(text){m->if(m.value.count {it.isDigit()}>=8)m.value.map {when(it){'O','o'->'0';'I','l'->'1';'B'->'8';'S'->'5';else->it}}.joinToString("")else m.value}
            val corrected=text!=original
            fun allowed(m:MatchResult,trailingBoundary:Boolean=true):Boolean {
                val before=text.take(m.range.first);val after=text.drop(m.range.last+1)
                return before.lastOrNull()?.isDigit()!=true&&(!trailingBoundary||after.firstOrNull()?.isDigit()!=true)&&!regex("(?:YT|ZT|ST|JD|SF|TT|JT|DPK)\\s*$").containsMatchIn(before)
            }
            fun append(kind:ScanKind,value:String,m:MatchResult){candidates.add(ScanCandidate(kind,value,line.confidence,text.trim()==m.value.trim()&&!merged&&!corrected,line.box))}
            regex("($phone)$extensionSeparator([0-9]{3,4})(?![0-9])").findAll(text).filter {allowed(it)}.forEach {m->val base=m.groupValues[1].filter {it.isDigit()};append(ScanKind.virtual,base+"转"+m.groupValues[2],m);candidates.add(ScanCandidate(ScanKind.phone,base,line.confidence,false,line.box));hints.add(base)}
            regex("($phone)(?:\\s*$extensionWord|[ \\t]+[0-9]{1,4}(?![0-9]))").findAll(text).filter {allowed(it,false)}.forEach {hints.add(it.groupValues[1].filter {it.isDigit()})}
            regex(phone).findAll(text).filter {allowed(it)}.forEach {append(ScanKind.phone,it.value.filter {ch->ch.isDigit()},it)}
            regex("(?:1[3-9][0-9][*＊xX×•·]{3,7}[0-9]{4}|1[*＊xX×•·]{6}[0-9]{4})").findAll(text).filter {allowed(it)}.forEach { m ->
                append(ScanKind.privacy, privacyValue(m.value.takeWhile { it.isDigit() }, m.value.takeLast(4)), m)
            }
        }
        lines.forEach {parse(it,false)}
        if(lineBreaks)lines.sortedBy {it.box.y}.zipWithNext().forEach {(a,b)->
            if(a.box.width>0&&b.box.width>0&&b.box.y-a.box.y-a.box.height<maxOf(a.box.height,b.box.height)*1.5&&kotlin.math.abs(a.box.x-b.box.x)<maxOf(a.box.width,b.box.width)*.5&&(a.text+b.text).length<=24&&Regex("^[0-9\\s*转专车ext分机#,，:：;；-]+$").matches(a.text+b.text))
                parse(ScanLine(a.text+b.text,minOf(a.confidence,b.confidence),a.box),true)
        }
        return ScanObservation(candidates,hints)
    }
    private data class Row(val text:String,val box:Box,val confidence:Double,val split:Boolean=false,val partitionSource:Int?=null,val partitionIndex:Int?=null)
    private data class Mask(val prefix:String,val tail:String,val strong:Boolean)
    @JvmStatic @JvmOverloads fun extract(lines:List<ScanLine>,lineBreaks:Boolean=false,imageBounds:Box=Box(),clippedBoxes:List<Box> = emptyList(),verticalClippedBoxes:List<Box> = emptyList(),phoneLineBreaks:Boolean?=null,extensionLineBreaks:Boolean?=null):ScanObservation {
        val started=System.nanoTime();var connections=0;var paths=0;var budgetExceeded=lines.size>64;var associationMs=0.0;var strongConnections=0;var weakConnections=0;var invalidMain=false;var outsideNeighborhood=0;var fieldBoundaries=0
        val joinPhone=phoneLineBreaks?:lineBreaks;val joinExtension=extensionLineBreaks?:lineBreaks
        val effectiveClips=clippedBoxes.toMutableList()
        fun normalize(raw:String):String = Regex("[0-9OoIlBS]{8,16}").replace(raw.replace('－','-').replace('　',' ')){m->if(m.value.count{it.isDigit()}>=7)m.value.map{when(it){'O','o'->'0';'I','l'->'1';'B'->'8';'S'->'5';else->it}}.joinToString("")else m.value}
        val label=regex("""^\s*(?:(?:顾客|客户)(?:号码|电话|手机(?:号码)?)|手机(?:号码)?|虚拟(?:号码|号)?|备用(?:号码|号)?|电话|联系(?:电话)?|话|机号码|机号)[：:\s]*""")
        fun labeled(s:String)=label.containsMatchIn(s)
        fun payload(s:String):String {
            var v=normalize(s).replaceFirst(label,"").trim()
            if(v.firstOrNull()?.isDigit()!=true&&!regex("""^(?:YT|ZT|ST|JD|SF|TT|JT|DPK)\s*""").containsMatchIn(v)) {
                val m=regex("""1(?=[0-9\s-]|$)""").find(v)
                if(m!=null&&!v.take(m.range.first).any{it.isDigit()||it in "*＊×•·^"}&&!v.take(m.range.first).trim().all{it in "xX_:-："})v=v.drop(m.range.first)
            }
            return v
        }
        fun digits(s:String)=s.filter{it in '0'..'9'}
        fun mask(s:String):Mask? {
            val m=regex("""^([0-9]{0,3})([^0-9\s]+)([0-9]{0,4})$""").matchEntire(s)?:return null
            val body=m.groupValues[2];val strong=body.any{it in "*＊xX×•·^"}
            // Masked names are not phone privacy fields.
            if(!body.all{it in "*＊xX×•·^_斗米关大美长女本水#+\$okatOKAT"||(!it.isLetterOrDigit()&&!it.isWhitespace())})return null
            return Mask(m.groupValues[1],m.groupValues[3],strong)
        }
        fun extensionTail(s:String)=regex("""^\s*(?:(?:车?[转专]|分机|ext\.?)[：:\s]*[0-9]{0,4}|[^0-9\s]{0,1}\s*[0-9]{1,4}|[^\p{L}0-9\s]{1,4})\s*$""").matches(s)
        fun contextSuffix(s:String):Boolean {
            val head=s.takeWhile{it !in '0'..'9'}.trim()
            if(head.isEmpty()||head.any{it in "*＊xX×•·^"}||head.all{it in "斗米关大美长女本水#+\$okatOKAT_"}||regex("转|专|分机|ext").containsMatchIn(head))return false
            return head.any{it.isLetter()}
        }
        fun startsNumber(s:String)=regex("^1(?:[ -]*[3-9](?:[ -]*[0-9]|$)|$)").containsMatchIn(s)
        fun address(s:String)=regex("""^\s*(?:地址|姓名|实付|原价|商品|备注)[：:\s]""").containsMatchIn(s)
        fun adjacent(a:Row,b:Row):Boolean {
            if(a.box.empty||b.box.empty)return false
            val h=maxOf(a.box.height,b.box.height);val ratio=a.box.height/maxOf(1.0,b.box.height)
            return b.box.cy-a.box.cy>=minOf(a.box.height,b.box.height)*.35&&b.box.y-a.box.bottom<=h*2&&ratio>=.5&&ratio<=2.0&&(a.box.intersects(Box(b.box.x,a.box.y,b.box.width,a.box.height))||kotlin.math.abs(a.box.x-b.box.x)<=h*2)
        }
        val rows=mutableListOf<Row>()
        val sourceLines=lines.flatMapIndexed { source,line->
            val found=regex(phone).findAll(line.text).filter{m->line.text.take(m.range.first).lastOrNull()?.isDigit()!=true&&line.text.drop(m.range.last+1).firstOrNull()?.isDigit()!=true}.toList()
            if(found.isEmpty())listOf(line) else {
                val prefix=line.text.take(found.first().range.first)
                val separatePrefix=prefix.any{it.isDigit()||it in "*＊xX×•·^"}
                if(found.size<=1&&!separatePrefix)listOf(line) else {
                    val pieces=mutableListOf<String>()
                    if(separatePrefix)pieces.add(prefix)
                    found.indices.forEach { index->
                        val begin=if(index==0&&!separatePrefix)0 else found[index].range.first
                        val end=if(index+1<found.size)found[index+1].range.first else line.text.length
                        pieces.add(line.text.substring(begin,end))
                    }
                    pieces.mapIndexed{index,value->ScanLine(value.trim(),line.confidence,line.box).also{it.partitionSource=source;it.partitionIndex=index}}
                }
            }
        }
        budgetExceeded=sourceLines.size>64
        val reserved=if(sourceLines.size<=64)sourceLines else sourceLines.mapIndexed { index,line->Triple(line,lexicalExtract(listOf(line)).candidates.isNotEmpty(),index) }.sortedWith(compareByDescending<Triple<ScanLine,Boolean,Int>>{it.second}.thenBy{it.first.box.y}.thenBy{it.first.box.x}.thenBy{it.third}).take(64).map{it.first}
        val selectedLines=reserved.sortedWith(compareBy<ScanLine>{it.box.y}.thenBy{it.box.x})
        for(line in selectedLines){
            val index=rows.indices.filter { index->
                val row=rows[index];val a=row.box;val b=line.box;val left=b.x<a.x
                val gap=if(left)a.x-b.right else b.x-a.right
                !(row.partitionSource!=null&&row.partitionSource==line.partitionSource&&row.partitionIndex!=line.partitionIndex)&&!(lexicalExtract(listOf(ScanLine(payload(row.text),row.confidence,Box()))).candidates.isNotEmpty()&&lexicalExtract(listOf(ScanLine(payload(line.text),line.confidence,Box()))).candidates.isNotEmpty())&&!a.empty&&!b.empty&&minOf(a.bottom,b.bottom)-maxOf(a.y,b.y)>=minOf(a.height,b.height)*.6&&
                kotlin.math.abs(a.cy-b.cy)<=minOf(a.height,b.height)*.5&&a.height/b.height>=.67&&a.height/b.height<=1.5&&
                gap>=-minOf(a.height,b.height)*.35&&gap<=maxOf(a.height,b.height)*3&&
                (if(left)!labeled(row.text)&&!address(row.text)else !labeled(line.text)&&!address(line.text))
            }.minByOrNull{kotlin.math.abs(rows[it].box.cy-line.box.cy)}
            if(index!=null){val old=rows[index];val left=line.box.x<old.box.x;rows[index]=Row(if(left)line.text+" "+old.text else old.text+" "+line.text,old.box.union(line.box),minOf(old.confidence,line.confidence),true)}
            else rows.add(Row(line.text,line.box,line.confidence,line.partitionSource!=null,line.partitionSource,line.partitionIndex))
        }
        rows.sortWith(compareBy<Row>{it.box.y}.thenBy{it.box.x})

        val extractMs=(System.nanoTime()-started)/1_000_000.0
        val fields=mutableListOf<ScanField>();val all=mutableListOf<ScanCandidate>();val hints=mutableSetOf<String>();var i=0
        // Allow a weak separator only after exactly the missing main digits.
        fun completesMain(value:String, missing:Int):Boolean {
            if (!joinPhone || missing !in 1..10 || value.length > 24) return false
            val match=regex("""([0-9]{1,10})\s*[_~〜,，.-]\s*[0-9]{3,4}""").matchEntire(value) ?: return false
            val prefix=match.groupValues[1]
            return prefix.length == missing && !(missing == 3 && startsNumber(prefix))
        }
        // A missing field boundary requires corroboration on the following row.
        fun sharedRow(value:String, missing:Int, index:Int):Pair<String,String>? {
            if (!joinPhone || missing !in 1..10 || value.length !in (missing+6)..40 ||
                !value.take(missing).all { it in '0'..'9' }) return null
            val rest=value.drop(missing)
            val m=regex("""\s*(?:转|分机|ext\.?|[_~〜,，.-])?\s*([0-9]{3,4})(\s*[;；,，/|]?\s*)(1[3-9][0-9]{1,8})""").matchEntire(rest) ?: return null
            val right=m.groupValues[3]
            if (m.groupValues[2].isEmpty()) {
                val below=rows.getOrNull(index+1) ?: return null
                if (!adjacent(rows[index],below) || !completesMain(below.text,11-right.length)) return null
            }
            return value.take(missing+m.groups[1]!!.range.last+1) to right
        }
        var sharedStart:Int?=null
        while(i<rows.size){
            val beginsShared=sharedStart
            sharedStart=null
            var sharedEnd:Pair<Int,Double>?=null
            var first=rows[i]
            // When the upper number is outside the viewfinder require both
            // a visible field boundary and a corroborating continuation.
            if (joinPhone && i+1<rows.size && first.text.length<=40 && first.text.any { it in ";；,，/|" }) {
                val m=regex("""[0-9]{1,10}\s*(?:转|分机|ext\.?|[_~〜,，.-])\s*[0-9]{3,4}\s*[;；,，/|]\s*(1[3-9][0-9]{1,8})""").matchEntire(first.text)
                val right=m?.groupValues?.get(1)
                if (right!=null && adjacent(first,rows[i+1]) && completesMain(rows[i+1].text,11-right.length)) {
                    first=first.copy(text=right,split=true)
                }
            }
            val group=mutableListOf(first);val firstPayload=payload(first.text)
            if(address(first.text)){i++;continue}
            val firstMask=mask(firstPayload)
            val legacy=lexicalExtract(listOf(ScanLine(firstPayload,first.confidence,first.box))).candidates
            if(firstMask==null&&!startsNumber(firstPayload)&&legacy.isEmpty()){i++;continue}
            paths++;var associationLimited=false;var j=i+1
            val hasContext=legacy.any{it.kind==ScanKind.phone}&&firstPayload.any{it.isLetter()}&&!regex("转|专|分机|ext").containsMatchIn(firstPayload)
            if((joinPhone||joinExtension)&&!hasContext&&firstMask==null){
              val searchStarted=System.nanoTime()
              while(j<rows.size){
                if(connections>=128||paths>64||associationMs+(System.nanoTime()-searchStarted)/1_000_000.0>4){budgetExceeded=true;associationLimited=true;break}
                connections++
                val next=rows[j];val p=payload(next.text)
                if(lexicalExtract(listOf(ScanLine(p,next.confidence,Box()))).candidates.any{it.kind==ScanKind.phone||it.kind==ScanKind.virtual}){fieldBoundaries++;break}
                if(!adjacent(group.last(),next)){outsideNeighborhood++;break}
                if(labeled(next.text)||address(next.text)){fieldBoundaries++;break}
                val consumed=digits(group.joinToString(""){payload(it.text)}).length
                if(mask(p)!=null && !completesMain(p,11-consumed)){fieldBoundaries++;break}
                if(j+1<rows.size){
                    val other=rows[j+1];val otherPayload=payload(other.text)
                    if(kotlin.math.abs(other.box.cy-next.box.cy)<=minOf(other.box.height,next.box.height)*.35&&adjacent(group.last(),other)&&digits(p).isNotEmpty()&&digits(otherPayload).isNotEmpty()&&!labeled(other.text)&&!address(other.text)&&mask(otherPayload)==null){associationLimited=true;break}
                }
                val split=sharedRow(p,11-consumed,j)
                if (split!=null) {
                    val (left,right)=split
                    sharedEnd=j to (next.box.x+next.box.width*left.length/p.length)
                    sharedStart=j
                    group.add(Row(left,next.box,next.confidence,split=true))
                    rows[j]=Row(right,next.box,next.confidence,split=true)
                    break
                }
                if(digits(p).isEmpty()&&(consumed<11||!joinExtension||group.any{digits(payload(it.text)).isEmpty()}))break
                if(p.count{!it.isDigit()&&!it.isWhitespace()}>6)break
                if(consumed<11){if(!joinPhone)break}
                else {if(!joinExtension)break
                    if(consumed==11&&!regex("转|专|分机|ext").containsMatchIn(firstPayload+p)&&!first.text.contains("虚拟")&&!first.text.contains("备用")){
                        val previous=group.last();val h=maxOf(previous.box.height,next.box.height)
                        val strong=payload(previous.text)==normalize(previous.text).trim()&&!previous.box.empty&&!next.box.empty&&next.box.y-previous.box.bottom<=h&&kotlin.math.abs(previous.box.x-next.box.x)<=h&&Regex("^[0-9]{1,4}$").matches(p)
                        if(!strong)break
                    }
                    val previous=group.last();val height=maxOf(previous.box.height,next.box.height)
                    // payload 会剥离“短信发至”等前缀，补第四位时必须核对原行。
                    val lastExtensionDigit = consumed == 14 && next.confidence >= .50 &&
                        next.text.trim() == p && p.length == 1 && p[0] in '0'..'9' &&
                        next.box.y - previous.box.bottom <= height && kotlin.math.abs(next.box.x - previous.box.x) <= height
                    if ((consumed >= 14 && !lastExtensionDigit) || p.isEmpty() || !extensionTail(p)) break
                }
                val previous=group.last();val h=maxOf(previous.box.height,next.box.height)
                if(next.box.y-previous.box.bottom<=h&&kotlin.math.abs(next.box.x-previous.box.x)<=h)strongConnections++ else weakConnections++
                group.add(next);j++
                if(digits(group.joinToString(""){payload(it.text)}).length>=15)break
            }
              associationMs+=(System.nanoTime()-searchStarted)/1_000_000.0
            }
            i=j
            val combined=group.joinToString(" "){payload(it.text)};val compact=combined.filterNot{it.isWhitespace()}
            val box=group.drop(1).fold(first.box){a,b->a.union(b.box)};val score=group.minOf{it.confidence}
            val candidates=mutableListOf<ScanCandidate>();val risks=mutableSetOf<FieldRisk>();var base="";var privacyOnly=false
            val isClipped=clippedBoxes.any{c->group.any{r->r.box.x<=c.x&&r.box.y<=c.y&&r.box.right>=c.right&&r.box.bottom>=c.bottom}};val margin=maxOf(2.0,minOf(6.0,first.box.height*.05))
            val interior=!imageBounds.empty&&box.x>imageBounds.x+margin&&box.right<imageBounds.right-margin&&box.y>imageBounds.y+margin&&box.bottom<imageBounds.bottom-margin
            fun emit(kind:ScanKind,value:String,direct:Boolean=false){
                val source=if(group.size==1&&!first.split)lines.firstOrNull{it.box==first.box&&it.text==first.text} else null
                val scores = if(source!=null && source.characterConfidences.size==source.text.length) {
                    val digits = source.text.toList().zip(source.characterConfidences).filter{it.first in '0'..'9'}.map{it.second}
                    // The fallback leading 1 has no OCR confidence. Score only observed digits.
                    if (kind == ScanKind.privacy) digits.takeLast(base.length + 4) else digits.take(value.count{it in '0'..'9'})
                } else emptyList()
                val candidateScore=if(scores.isNotEmpty())minOf(score,scores.average())else score
                candidates.add(ScanCandidate(kind,value,candidateScore,direct&&!associationLimited&&(scores.minOrNull()?:1.0)>=.90,box))
            }
            val masked=mask(compact)
            if(masked!=null){
                privacyOnly=true;base=masked.prefix
                if(masked.strong&&masked.tail.length==4){
                    if (!regex("1(?:[3-9][0-9]?)?").matches(masked.prefix)) base = ""
                    emit(ScanKind.privacy,privacyValue(base,masked.tail))
                }else risks.add(FieldRisk.privacy)
            }else{
                var numeric=combined
                val old=legacy.firstOrNull{it.kind==ScanKind.phone||it.kind==ScanKind.virtual}
                if(!startsNumber(numeric)&&old!=null){base=old.value.take(11);candidates.addAll(legacy.map{ScanCandidate(it.kind,it.value,it.confidence,false,box)});numeric=""}
                if(startsNumber(numeric)){
                    val rawDigits=digits(numeric)
                    if(rawDigits.length<11)base=rawDigits
                    else{
                        base=rawDigits.take(11);var seen=0;var boundary=numeric.length
                        for(index in numeric.indices)if(numeric[index].isDigit()){seen++;if(seen==11){boundary=index+1;break}}
                        val mainPart=numeric.take(boundary);val rest=numeric.drop(boundary);val body=mainPart.filterNot{it.isDigit()}
                        val validMain=Regex("^1[3-9][0-9]{9}$").matches(base)&&body.all{!it.isLetter()&&it !in "*＊×^"}
                        if(validMain){
                            val ext=digits(rest);val gap=rest.takeWhile{!it.isDigit()};val after=rest.drop(gap.length)
                            val validGap=gap.count{!it.isWhitespace()}<=4&&!gap.contains("地址")&&!gap.contains("手机")&&gap.count{it in "*＊xX×•·"}<=1
                            val virtualContext=regex("""^([0-9]{3,4})(?![0-9])(.+)$""").matchEntire(after)
                            if(validGap&&virtualContext!=null&&contextSuffix(virtualContext.groupValues[2])&&!(gap.isBlank()&&virtualContext.groupValues[1].length==4&&(virtualContext.groupValues[1].startsWith("4")||virtualContext.groupValues[1].startsWith("5")))){emit(ScanKind.virtual,base+"转"+virtualContext.groupValues[1],false);hints.add(base)}
                            else if(contextSuffix(rest)&&!(validGap&&ext.length in 3..4&&after.all{it.isDigit()||it.isWhitespace()}))emit(ScanKind.phone,base,false)
                            else if(rest.isEmpty())emit(ScanKind.phone,base,regex("^1[3-9][0-9]").containsMatchIn(numeric)&&group.size==1&&!first.split&&normalize(first.text)==first.text&&(first.text.trim()==firstPayload||labeled(first.text)))
                            else if (ext.isEmpty() && rest.all { it.isWhitespace() || it in "._-，,。:：/／|｜" }) {
                                emit(ScanKind.phone, base, direct = false)
                            }
                            else if(ext.isEmpty()||ext.length<3){risks.add(FieldRisk.incompleteExtension);hints.add(base)}
                            else if(ext.length in 3..4&&after.all{it.isDigit()||it.isWhitespace()}&&validGap){
                                run{emit(ScanKind.virtual,base+"转"+ext,!(gap.isBlank()&&ext.length==4&&(ext.startsWith("4")||ext.startsWith("5")))&&legacy.any{it.kind==ScanKind.virtual&&it.value==base+"转"+ext&&it.direct}&&group.size==1&&!first.split&&normalize(first.text)==first.text&&(first.text.trim()==firstPayload||labeled(first.text)));hints.add(base)}
                            }else {risks.add(FieldRisk.ambiguous);if(rawDigits.length>15)invalidMain=true}
                        }else invalidMain=true
                    }
                }
                if(regex("""^(?:YT|ZT|ST|JD|SF|TT|JT|DPK)\s*""").containsMatchIn(firstPayload)){candidates.clear();base=""}
            }
            val virtualBases=candidates.filter{it.kind==ScanKind.virtual}.map{it.value.take(11)}.toSet()
            val seenKeys=mutableSetOf<String>()
            candidates.removeAll{(it.kind==ScanKind.phone&&it.value in virtualBases)||!seenKeys.add(it.key)}
            val verticalCuts=verticalClippedBoxes.filter{c->group.any{r->r.box.x<=c.x&&r.box.y<=c.y&&r.box.right>=c.right&&r.box.bottom>=c.bottom}}
            val completePhone=candidates.size==1&&candidates[0].kind==ScanKind.phone&&risks.isEmpty()
            val readableVirtual=candidates.size==1&&candidates[0].kind==ScanKind.virtual&&risks.isEmpty()
            if((isClipped||verticalCuts.isNotEmpty())&&completePhone){
                if(isClipped)for(index in candidates.indices)candidates[index]=candidates[index].copy(direct=false)
            }else if((isClipped&&!readableVirtual)||(verticalCuts.isNotEmpty()&&!readableVirtual)){risks.add(FieldRisk.clipped);effectiveClips.addAll(verticalCuts)}
            if(candidates.isEmpty()&&risks.isEmpty()&&base.length<=4&&!labeled(first.text))continue
            if(associationLimited&&candidates.isEmpty()&&base.isNotEmpty())risks.add(FieldRisk.ambiguous)
            if(candidates.isNotEmpty()||base.isNotEmpty()||risks.isNotEmpty()){
                fields.add(ScanField(first.box,box,candidates.toList(),risks,base,interior,privacyOnly).also{
                    if (privacyOnly && group.size == 1 && risks == setOf(FieldRisk.privacy)) {
                        val weak = regex("""(1(?:[3-9][0-9]?)?)?[斗米关大美长女本水]{2,7}([0-9]{4})""").matchEntire(compact)
                        if (weak != null) it.uncertainPrivacyKey = "privacy:" + privacyValue(base, weak.groupValues[2])
                    }
                    it.sharedStart=beginsShared
                    it.sharedEnd=sharedEnd
                    if(group.size==1){it.partitionSource=first.partitionSource;it.partitionIndex=first.partitionIndex}
                })
                all.addAll(candidates)
            }
        }
        return ScanObservation(all,hints,fields=fields,sourceLines=lines,imageBounds=imageBounds,clippedBoxes=effectiveClips).also {
            val totalMs=(System.nanoTime()-started)/1_000_000.0
            val reason=when{budgetExceeded->11;fields.any{FieldRisk.incompleteExtension in it.risks}->6;all.isEmpty()&&fields.any{it.privacyOnly}->2;all.isEmpty()&&(invalidMain||fields.any{it.baseHint.isNotEmpty()&&it.baseHint.length<11})->5;fields.any{FieldRisk.ambiguous in it.risks}->7;all.isEmpty()->1;else->0}
            it.layoutMetrics=mapOf("fragmentCount" to selectedLines.size.toDouble(),"connectionCount" to connections.toDouble(),"pathCount" to paths.toDouble(),"layoutCandidateCount" to all.size.toDouble(),"targetCount" to fields.size.toDouble(),"outsideNeighborhood" to outsideNeighborhood.toDouble(),"fieldBoundaryCount" to fieldBoundaries.toDouble(),"strongConnections" to strongConnections.toDouble(),"weakConnections" to weakConnections.toDouble(),"budgetExceeded" to if(budgetExceeded)1.0 else 0.0,"layoutReasonCode" to reason.toDouble(),"extractMs" to extractMs,"associationMs" to associationMs,"validationMs" to maxOf(0.0,totalMs-extractMs-associationMs),"layoutMs" to totalMs)
        }
    }
}
