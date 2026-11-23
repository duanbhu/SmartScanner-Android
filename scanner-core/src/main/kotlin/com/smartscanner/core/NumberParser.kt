package com.smartscanner.core

object NumberParser {
    private const val phone="1[3-9][0-9](?:[ -]?[0-9]{4}){2}"
    private const val extensionWord="(?:车?[转专]|ext\\.?|分机|[$#*,，;；.。:：/／|｜·•~〜_-])"
    private const val extensionSeparator="(?:\\s*$extensionWord\\s*|[ \\t]+|(?=[0-9]))"
    private fun regex(s:String)=Regex(s,RegexOption.IGNORE_CASE)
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
            regex("(?:1[3-9][0-9][*＊xX×•·]{3,7}[0-9]{4}|1[*＊xX×•·]{6}[0-9]{4})").findAll(text).filter {allowed(it)}.forEach {m->val prefix=if(m.value[1].isDigit())m.value.take(3)+"****" else "1******";append(ScanKind.privacy,prefix+m.value.takeLast(4),m)}
        }
        lines.forEach {parse(it,false)}
        if(lineBreaks)lines.sortedBy {it.box.y}.zipWithNext().forEach {(a,b)->
            if(a.box.width>0&&b.box.width>0&&b.box.y-a.box.y-a.box.height<maxOf(a.box.height,b.box.height)*1.5&&kotlin.math.abs(a.box.x-b.box.x)<maxOf(a.box.width,b.box.width)*.5&&(a.text+b.text).length<=24&&Regex("^[0-9\\s*转专车ext分机#,，:：;；-]+$").matches(a.text+b.text))
                parse(ScanLine(a.text+b.text,minOf(a.confidence,b.confidence),a.box),true)
        }
        return ScanObservation(candidates,hints)
    }
    private data class Row(val text:String,val box:Box,val confidence:Double,val split:Boolean=false)
    private data class Mask(val prefix:String,val body:String,val tail:String,val strong:Boolean)
    @JvmStatic @JvmOverloads fun extract(lines:List<ScanLine>,lineBreaks:Boolean=false,imageBounds:Box=Box(),clippedBoxes:List<Box> = emptyList(),verticalClippedBoxes:List<Box> = emptyList()):ScanObservation {
        val effectiveClips=clippedBoxes.toMutableList()
        fun normalize(raw:String):String = Regex("[0-9OoIlBS]{8,16}").replace(raw.replace('－','-').replace('　',' ')){m->if(m.value.count{it.isDigit()}>=7)m.value.map{when(it){'O','o'->'0';'I','l'->'1';'B'->'8';'S'->'5';else->it}}.joinToString("")else m.value}
        val label=regex("""^\s*(?:手机(?:号码)?|虚拟(?:号码|号)?|备用(?:号码|号)?|电话|联系(?:电话)?|话|机号码|机号)[：:\s]*""")
        fun labeled(s:String)=label.containsMatchIn(s)
        fun payload(s:String)=normalize(s).replaceFirst(label,"").trim()
        fun digits(s:String)=s.filter{it in '0'..'9'}
        fun mask(s:String):Mask? {
            val m=regex("""^([0-9]{0,3})([^0-9\s]+)([0-9]{0,4})$""").matchEntire(s)?:return null
            val body=m.groupValues[2];val strong=body.any{it in "*＊xX×•·^"}
            // Masked names are not phone privacy fields.
            if(!body.all{it in "*＊xX×•·^_斗米关大美长女本水#+\$okatOKAT"||(!it.isLetterOrDigit()&&!it.isWhitespace())})return null
            return Mask(m.groupValues[1],body,m.groupValues[3],strong)
        }
        fun extensionTail(s:String)=regex("""^\s*(?:(?:车?[转专]|分机|ext\.?)[：:\s]*[0-9]{0,4}|[^0-9\s]{0,1}\s*[0-9]{1,4}|[^\p{L}0-9\s]{1,4})\s*$""").matches(s)
        fun startsNumber(s:String)=regex("^1[3-9][0-9]").containsMatchIn(s)
        fun address(s:String)=regex("""^\s*(?:地址|姓名|实付|原价|商品|备注)[：:\s]""").containsMatchIn(s)
        fun adjacent(a:Row,b:Row):Boolean {
            if(a.box.empty||b.box.empty)return false
            val h=maxOf(a.box.height,b.box.height);val ratio=a.box.height/maxOf(1.0,b.box.height)
            return b.box.cy-a.box.cy>=minOf(a.box.height,b.box.height)*.35&&b.box.y-a.box.bottom<=h*1.5&&ratio>=.7&&ratio<=1.4&&(a.box.intersects(Box(b.box.x,a.box.y,b.box.width,a.box.height))||kotlin.math.abs(a.box.x-b.box.x)<=maxOf(a.box.width,b.box.width))
        }
        val rows=mutableListOf<Row>()
        for(line in lines.sortedWith(compareBy<ScanLine>{it.box.y}.thenBy{it.box.x})){
            val index=rows.indices.filter { index->
                val row=rows[index];val a=row.box;val b=line.box;val left=b.x<a.x
                val gap=if(left)a.x-b.right else b.x-a.right
                !a.empty&&!b.empty&&minOf(a.bottom,b.bottom)-maxOf(a.y,b.y)>=minOf(a.height,b.height)*.6&&
                kotlin.math.abs(a.cy-b.cy)<=minOf(a.height,b.height)*.5&&a.height/b.height>=.67&&a.height/b.height<=1.5&&
                gap>=-minOf(a.height,b.height)*.35&&gap<=maxOf(a.height,b.height)*3&&
                (if(left)!labeled(row.text)&&!address(row.text)else !labeled(line.text)&&!address(line.text))
            }.minByOrNull{kotlin.math.abs(rows[it].box.cy-line.box.cy)}
            if(index!=null){val old=rows[index];val left=line.box.x<old.box.x;rows[index]=Row(if(left)line.text+" "+old.text else old.text+" "+line.text,old.box.union(line.box),minOf(old.confidence,line.confidence),true)}
            else rows.add(Row(line.text,line.box,line.confidence))
        }
        rows.sortWith(compareBy<Row>{it.box.y}.thenBy{it.box.x})

        val fields=mutableListOf<ScanField>();val all=mutableListOf<ScanCandidate>();val hints=mutableSetOf<String>();var i=0
        while(i<rows.size){
            val first=rows[i];val group=mutableListOf(first);val firstPayload=payload(first.text)
            if(address(first.text)){i++;continue}
            val firstMask=mask(firstPayload);val startDigits=digits(firstPayload)
            val legacy=lexicalExtract(listOf(ScanLine(firstPayload,first.confidence,first.box))).candidates
            if(firstMask==null&&!startsNumber(firstPayload)&&legacy.isEmpty()){i++;continue}
            var j=i+1
            if(lineBreaks)while(j<rows.size&&group.size<3){
                val next=rows[j];val p=payload(next.text)
                if(!adjacent(group.last(),next)||labeled(next.text)||address(next.text)||mask(p)!=null)break
                val consumed=digits(group.joinToString(""){payload(it.text)}).length
                if(p.count{!it.isDigit()&&!it.isWhitespace()}>6)break
                if(firstMask!=null){if(group.size!=1||!Regex("^[0-9]{4}$").matches(p))break}
                else if(consumed>=11){val lastExtensionDigit=consumed==14&&Regex("^[0-9]$").matches(p);if(group.size!=1||(consumed>=14&&!lastExtensionDigit)||p.isEmpty()||!extensionTail(p))break}
                group.add(next);j++
                if(firstMask!=null||digits(group.joinToString(""){payload(it.text)}).length>=14)break
            }
            i=j
            val combined=group.joinToString(" "){payload(it.text)};val compact=combined.filterNot{it.isWhitespace()}
            val box=group.drop(1).fold(first.box){a,b->a.union(b.box)};val score=group.minOf{it.confidence}
            val candidates=mutableListOf<ScanCandidate>();val risks=mutableSetOf<FieldRisk>();var base="";var privacyOnly=false
            val isClipped=clippedBoxes.any{c->group.any{r->r.box.x<=c.x&&r.box.y<=c.y&&r.box.right>=c.right&&r.box.bottom>=c.bottom}};val margin=maxOf(2.0,minOf(6.0,first.box.height*.05))
            val interior=!imageBounds.empty&&box.x>imageBounds.x+margin&&box.right<imageBounds.right-margin&&box.y>imageBounds.y+margin&&box.bottom<imageBounds.bottom-margin
            fun emit(kind:ScanKind,value:String,direct:Boolean=false){candidates.add(ScanCandidate(kind,value,score,direct,box))}
            val masked=mask(compact)
            if(masked!=null){
                privacyOnly=true;base=masked.prefix
                if(masked.strong&&masked.tail.length==4){
                    val standard3=masked.prefix.length==3&&Regex("^1[3-9][0-9]$").matches(masked.prefix)&&masked.body.length in 3..7
                    val standard1=masked.prefix=="1"&&masked.body.length==6&&masked.body.all{it in "*＊xX×•·"}
                    emit(ScanKind.privacy,masked.prefix+(if(standard3)"****" else if(standard1)"******" else "*")+masked.tail)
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
                            val explicit=regex("转|专|ext|分机").containsMatchIn(gap)||regex("转|专|ext|分机").containsMatchIn(payload(first.text))
                            val crossBare=group.size>1&&startDigits.length==11&&!explicit&&gap.trim().isEmpty()&&!first.text.contains("虚拟")&&!first.text.contains("备用")
                            val validGap=gap.length<=4&&!gap.contains("地址")&&!gap.contains("手机")&&gap.count{it in "*＊xX×•·"}<=1
                            if(rest.isEmpty())emit(ScanKind.phone,base,group.size==1&&!first.split&&normalize(first.text)==first.text&&(first.text.trim()==firstPayload||labeled(first.text)))
                            else if(ext.isEmpty()||ext.length<3){risks.add(FieldRisk.incompleteExtension);hints.add(base)}
                            else if(ext.length in 3..4&&after.all{it.isDigit()||it.isWhitespace()}&&validGap){
                                val ambiguousDigitMarker=gap.isBlank()&&(ext.startsWith("4")||ext.startsWith("5"))&&ext.length==4
                                if(crossBare||ambiguousDigitMarker)risks.add(FieldRisk.ambiguous)
                                else{emit(ScanKind.virtual,base+"转"+ext,legacy.any{it.kind==ScanKind.virtual&&it.value==base+"转"+ext&&it.direct}&&group.size==1&&!first.split&&normalize(first.text)==first.text&&(first.text.trim()==firstPayload||labeled(first.text)));hints.add(base)}
                            }else risks.add(FieldRisk.ambiguous)
                        }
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
            if((isClipped&&!readableVirtual)||(verticalCuts.isNotEmpty()&&!completePhone&&!readableVirtual)){risks.add(FieldRisk.clipped);effectiveClips.addAll(verticalCuts)}
            if(candidates.isNotEmpty()||base.isNotEmpty()||risks.isNotEmpty()){fields.add(ScanField(first.box,box,candidates.toList(),risks,base,interior,privacyOnly));all.addAll(candidates)}
        }
        return ScanObservation(all,hints,fields=fields,sourceLines=lines,imageBounds=imageBounds,clippedBoxes=effectiveClips)
    }
}
