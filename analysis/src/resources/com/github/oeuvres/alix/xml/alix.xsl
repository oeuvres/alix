<?xml version="1.0" encoding="UTF-8"?>
<!-- To index TEI files in lucene with Alix LGPL http://www.gnu.org/licenses/lgpl.html
  © 2022 Frederic.Glorieux@fictif.org & unige.ch
  © 2019 Frederic.Glorieux@fictif.org & Opteos
-->
<xsl:transform version="1.0"
  xmlns:xsl="http://www.w3.org/1999/XSL/Transform"
  xmlns="http://www.w3.org/1999/xhtml"
  
  xmlns:alix="https://github.com/oeuvres/alix/ns"
  xmlns:tei="http://www.tei-c.org/ns/1.0"
  exclude-result-prefixes="tei"
  xmlns:exslt="http://exslt.org/common"
  xmlns:saxon="http://saxon.sf.net/"
  extension-element-prefixes="exslt saxon"
  >
  <xsl:include href="tei_html/tei_flow_html.xsl"/>
  <xsl:include href="tei_html/tei_toc_html.xsl"/>
  <xsl:include href="tei_html/tei_notes_html.xsl"/>
  <!-- keep xml indent or toc will be… compact -->
  <xsl:output xmlns:h="http://www.w3.org/1999/xhtml" indent="yes" encoding="UTF-8" method="xml" omit-xml-declaration="yes"
    suppress-indentation="
      h:a
      h:abbr
      h:b
      h:code
      h:data
      h:dd
      h:dt
      h:em
      h:h1
      h:h2
      h:h3
      h:h4
      h:h5
      h:h6
      h:i
      h:li
      h:p
      h:small
      h:span
      h:strong
      h:sub
      h:sup
      h:td
      h:th
    "
  />
  <!-- chapter split policy -->
  <xsl:key name="split" match="
    tei:*[self::tei:div or self::tei:div1 or self::tei:div2][normalize-space(.) != ''][@type][
    contains(@type, 'article')
    or contains(@type, 'chapter')
    or contains(@subtype, 'split')
    or contains(@type, 'act')
    or contains(@type, 'poem')
    or contains(@type, 'letter')
    ]
    | tei:group/tei:text
    " use="generate-id(.)"/>
  <!-- For links in TOC -->
  <xsl:variable name="split" select=".//tei:div[key('split', generate-id())]"/>
  <xsl:variable name="idHigh"
    select="/*/tei:teiHeader/tei:encodingDesc/tei:refsDecl/tei:citeStructure/@use = '@xml:id'"/>
  <!-- Name of file, provided by caller -->
  <xsl:param name="filename"/>
  <!--  clean url -->
  <xsl:variable name="_ext"/>

  <!-- Root authors, maybe replicated at chapter level -->
  <xsl:variable name="author-fields">
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt">
      <xsl:for-each select="tei:author|tei:principal">
        <xsl:variable name="value">
          <xsl:apply-templates select="." mode="key"/>
        </xsl:variable>
        <xsl:if test="position() = 1">
          <alix:field name="author1" type="category" value="{normalize-space($value)}"/>
        </xsl:if>
        <alix:field name="author" type="facet" value="{normalize-space($value)}"/>
      </xsl:for-each>
    </xsl:for-each>
  </xsl:variable>

  <xsl:variable name="rights">
    <xsl:choose>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt[not(tei:availability)]"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability[not(@status)]"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability[@status='free']"/>
      <xsl:when
        test="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability/tei:licence[contains(@target, 'creativecommons.org')]"/>
      <xsl:otherwise>
        <xsl:for-each
          select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:publicationStmt/tei:availability/*">
          <xsl:apply-templates select="."/>
        </xsl:for-each>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:variable>

  <xsl:variable name="hourglass">
    <xsl:if test="/*/@cert and /*/@cert = 'low'"> hourglass</xsl:if>
  </xsl:variable>

  <!-- Get metas as a global var to insert fields in all chapters -->
  <xsl:variable name="info">
    <xsl:if test="$rights != ''">
      <alix:field name="rights" type="store">
        <xsl:copy-of select="$rights"/>
      </alix:field>
    </xsl:if>
  </xsl:variable>


  <!-- tags to add at text level (not the book cover) for better stats -->
  <xsl:variable name="tags">
    <xsl:for-each select="/*/tei:teiHeader/tei:profileDesc/tei:textClass/tei:keywords//tei:term">
      <xsl:variable name="value">
        <xsl:apply-templates select="." mode="key"/>
      </xsl:variable>
      <xsl:choose>
        <xsl:when test="normalize-space($value) = ''"/>
        <xsl:when test="@type and normalize-space(@type) != ''">
          <alix:field name="{@type}" type="facet" value="{normalize-space($value)}"/>
        </xsl:when>
        <xsl:otherwise>
          <alix:field name="term" type="facet" value="{normalize-space($value)}"/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:variable>

  <xsl:variable name="byline">
    <xsl:variable name="source-byline">
      <xsl:apply-templates select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:biblStruct" mode="byline"/>
    </xsl:variable>
    <xsl:choose>
      <xsl:when test="normalize-space($source-byline) != ''">
        <xsl:copy-of select="$source-byline"/>
      </xsl:when>
      <xsl:otherwise>
        <xsl:apply-templates select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:titleStmt" mode="byline"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:variable>

  <!-- One stored HTML hit line per indexed TEI document or chapter. -->
  <xsl:template name="alix:docline">
    <xsl:param name="hit" select="/.."/>
    <xsl:param name="byline"/>
    <xsl:param name="year"/>
    <xsl:param name="title"/>
    <xsl:param name="subtitle"/>
    <xsl:variable name="has-year" select="string-length($year) = 4 and translate($year, '0123456789', '') = ''"/>
    <xsl:variable name="has-title" select="normalize-space($title) != ''"/>
    <xsl:variable name="has-subtitle" select="normalize-space($subtitle) != '' and normalize-space($subtitle) != normalize-space($title)"/>
    <alix:field name="docline" type="store">
      <xsl:choose>
        <!-- An editorial hit belongs only to the current document. -->
        <xsl:when test="$hit[normalize-space(.) != '']">
          <xsl:for-each select="$hit[normalize-space(.) != ''][1]">
            <xsl:choose>
              <xsl:when test="normalize-space(@rend) != ''">
                <span class="{normalize-space(@rend)}">
                  <xsl:apply-templates/>
                </span>
              </xsl:when>
              <xsl:otherwise>
                <xsl:apply-templates/>
              </xsl:otherwise>
            </xsl:choose>
          </xsl:for-each>
        </xsl:when>
        <xsl:otherwise>
          <xsl:if test="normalize-space($byline) != ''">
            <span class="byline">
              <xsl:copy-of select="$byline"/>
              <xsl:if test="$has-year or $has-title or $has-subtitle"><xsl:text>, </xsl:text></xsl:if>
            </span>
          </xsl:if>
          <xsl:if test="$has-year">
            <span class="year">
              <xsl:value-of select="$year"/>
              <xsl:if test="$has-title or $has-subtitle"><xsl:text>, </xsl:text></xsl:if>
            </span>
          </xsl:if>
          <xsl:if test="$has-title">
            <em class="title"><xsl:copy-of select="$title"/></em>
          </xsl:if>
          <xsl:if test="$has-subtitle">
            <xsl:if test="$has-title"><xsl:text> — </xsl:text></xsl:if>
            <span class="chapter-title"><xsl:copy-of select="$subtitle"/></span>
          </xsl:if>
          <xsl:if test="not($has-title or $has-subtitle or $has-year) and normalize-space($byline) = ''">
            <xsl:choose>
              <xsl:when test="@xml:id"><xsl:value-of select="@xml:id"/></xsl:when>
              <xsl:otherwise><xsl:value-of select="$filename"/></xsl:otherwise>
            </xsl:choose>
          </xsl:if>
        </xsl:otherwise>
      </xsl:choose>
    </alix:field>
  </xsl:template>

  <xsl:template match="/alix:*" priority="1">
    <xsl:copy-of select="."/>
  </xsl:template>

  <!-- Root: preserve the historical Alix document/book distinction. -->
  <xsl:template match="/*">
    <xsl:choose>
      <xsl:when test="@type = 'article' or @type = 'document'">
        <alix:document xmlns="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype" select="@type"/>
          </xsl:call-template>
        </alix:document>
      </xsl:when>
      <xsl:otherwise>
        <alix:book xmlns="http://www.w3.org/1999/xhtml">
          <xsl:call-template name="alix:root">
            <xsl:with-param name="doctype" select="'book'"/>
          </xsl:call-template>
        </alix:book>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="alix:root">
    <xsl:param name="doctype"/>
    <xsl:attribute name="xml:id">
      <xsl:choose>
        <xsl:when test="/*/@xml:id and /*/@xml:id != ''">
          <xsl:value-of select="@xml:id"/>
        </xsl:when>
        <xsl:when test="$filename != ''">
          <xsl:value-of select="$filename"/>
        </xsl:when>
        <xsl:otherwise>
          <xsl:message terminate="no">NO id for this document, will be hard to retrieve. Set
            xsl:param $filename on call, or set /tei:TEI/@xml:id in your sourcefile</xsl:message>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:attribute>
    <xsl:if test="/*/@cert">
      <alix:field name="cert" type="category" value="{normalize-space(/*/@cert)}"/>
    </xsl:if>
    <alix:field name="title" type="store">
      <xsl:copy-of select="$doctitle"/>
    </alix:field>
    <xsl:variable name="year" select="substring($docdate, 1, 4)"/>
    <xsl:call-template name="alix:docline">
      <xsl:with-param name="hit" select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:notesStmt/tei:note[@type = 'bibl']/tei:bibl[@type = 'hit']
        | /tei:TEI/tei:teiHeader/tei:fileDesc/tei:notesStmt/tei:bibl[@type = 'hit']"/>
      <xsl:with-param name="byline" select="$byline"/>
      <xsl:with-param name="year" select="$year"/>
      <xsl:with-param name="title" select="$doctitle"/>
    </xsl:call-template>
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:notesStmt">
      <xsl:call-template name="note-bibl"/>
    </xsl:for-each>

    <xsl:copy-of select="$author-fields"/>
    <xsl:copy-of select="$info"/>
    <xsl:if test="string-length($year) = 4 and translate($year, '0123456789', '') = ''">
      <alix:field name="year" type="int" value="{$year}"/>
    </xsl:if>
    <xsl:if test="@type">
      <alix:field name="type" type="category" value="{@type}"/>
    </xsl:if>
    <alix:field name="toc" type="store">
      <xsl:call-template name="toc">
        <xsl:with-param name="class"/>
      </xsl:call-template>
    </alix:field>
    <xsl:if test="normalize-space($byline) != ''">
      <alix:field name="byline" type="store">
        <xsl:copy-of select="$byline"/>
      </alix:field>
    </xsl:if>
    <xsl:for-each select="/tei:TEI/tei:teiHeader/tei:fileDesc/tei:sourceDesc/tei:bibl[1]">
      <alix:field name="source" type="store">
        <xsl:apply-templates/>
      </alix:field>
    </xsl:for-each>
    <xsl:call-template name="links"/>
    <xsl:choose>
      <xsl:when test="$doctype = 'book'">
        <!-- No tags for a book -->
        <!-- process chapters -->
        <xsl:apply-templates mode="alix" select="*"/>
      </xsl:when>
      <xsl:otherwise>
        <!-- Do not copy tags for book field cover -->
        <xsl:copy-of select="$tags"/>
        <xsl:call-template name="alix:content">
          <xsl:with-param name="container" select="/tei:TEI/tei:text/tei:body"/>
          <xsl:with-param name="doctype" select="$doctype"/>
          <xsl:with-param name="byline" select="$byline"/>
          <xsl:with-param name="year" select="$year"/>
          <xsl:with-param name="footnote-scope" select="/tei:TEI/tei:text"/>
        </xsl:call-template>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <!-- Default mode alix -->
  <xsl:template match="tei:teiHeader" mode="alix"/>
  <xsl:template match="/tei:TEI/tei:text/tei:front" mode="alix"/>
  <xsl:template match="/tei:TEI/tei:text/tei:back" mode="alix"/>
  <xsl:template match="*" mode="alix">
    <xsl:apply-templates select="*" mode="alix"/>
  </xsl:template>

  <!-- Do not output pages -->
  <xsl:template match="tei:pb" priority="2">
    <xsl:text>&#10;</xsl:text>
  </xsl:template>
  <!-- no output -->
  <xsl:template match="tei:trailer" priority="1"/>

  <xsl:template mode="alix" match="
    tei:text | tei:group | tei:body |
    tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6 | tei:div7
    ">
    <xsl:choose>
      <!-- part with sections to split (as piaget-site.xsl): a chapter for its own content
      before its first section, if substantial, then the sections -->
      <xsl:when test="descendant::*[key('split', generate-id())]">
        <xsl:variable name="before" select="(
            tei:back | tei:body | tei:front | tei:group
          | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6
          )[1]"/>
        <xsl:variable name="blocks" select="$before/preceding-sibling::tei:*"/>
        <xsl:if test="$blocks[not(self::tei:head)][not(self::tei:pb)][not(self::tei:index)][not(self::tei:note[@type = 'bibl'])]">
          <xsl:call-template name="chapter"/>
        </xsl:if>
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- declared section -->
      <xsl:when test="
           contains(@type, 'article')
        or contains(@type, 'chapter')
        or contains(@subtype, 'split')
        or contains(@type, 'act')
        or contains(@type, 'poem')
        or contains(@type, 'letter')
        ">
        <xsl:call-template name="chapter"/>
      </xsl:when>
      <!-- section container -->
      <xsl:when test="
      descendant::*[
        contains(@type, 'article')
        or contains(@type, 'chapter')
        or contains(@subtype, 'split')
        or contains(@type, 'act')
        or contains(@type, 'poem')
        or contains(@type, 'letter')
       ]">
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- blocks of text, open a chapter -->
      <xsl:when test="tei:argument | tei:l | tei:list | tei:p | tei:s | tei:table">
        <xsl:call-template name="chapter"/>
      </xsl:when>
      <xsl:when test="self::tei:body">
        <xsl:apply-templates select="*" mode="alix"/>
      </xsl:when>
      <!-- maybe not best grain -->
      <xsl:otherwise>
        <xsl:call-template name="chapter"/>
      </xsl:otherwise>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="next">
    <xsl:choose>
      <xsl:when test="following-sibling::*[1]">
        <xsl:apply-templates select="following-sibling::*[1]" mode="analytic"/>
      </xsl:when>
      <xsl:when test="following::*[1]">
        <xsl:variable name="next"
          select="following::*[1]/descendant::*[contains(' article chapter act poem letter ', @type) or @subtype = 'split'][1]"/>
        <xsl:choose>
          <xsl:when test="$next">
            <xsl:apply-templates select="$next" mode="analytic"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:apply-templates select="following::*[1]" mode="analytic"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <xsl:template name="prev">
    <xsl:choose>
      <xsl:when test="preceding-sibling::*[1]">
        <xsl:apply-templates select="preceding-sibling::*[1]" mode="analytic"/>
      </xsl:when>
      <xsl:when test="preceding::*[1][not(ancestor-or-self::tei:teiHeader)]">
        <xsl:apply-templates select="preceding::*[1]" mode="analytic"/>
      </xsl:when>
    </xsl:choose>
  </xsl:template>

  <xsl:template match="*" mode="analytic">
    <xsl:for-each
      select="ancestor-or-self::*[not(self::tei:TEI)][not(self::tei:text)][not(self::tei:body)]">
      <xsl:if test="position() != 1"> — </xsl:if>
      <xsl:apply-templates select="." mode="title"/>
    </xsl:for-each>
  </xsl:template>


  <xsl:template name="bibl-booktitle">
    <xsl:apply-templates select="tei:monogr/tei:title/node()"/>
    <xsl:for-each select="(tei:monogr/tei:edition)[1]">
      <xsl:text> ; </xsl:text>
      <xsl:choose>
        <!-- NaN -->
        <xsl:when test="not(number(.) = number(.))">
          <xsl:value-of select="."/>
        </xsl:when>
        <!-- no precision for first edition -->
        <xsl:when test="number(.) = 1"/>
        <xsl:otherwise>
          <xsl:value-of select="."/>
          <xsl:text>ᵉ ed.</xsl:text>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>

  <xsl:template name="chapter">
    <xsl:variable name="bibl" select="(tei:note[@type = 'bibl']/tei:biblStruct)[1]"/>
    <alix:chapter>
      <!-- id is here supposed to be unique ; maybe dangerous… -->
      <xsl:if test="@xml:id">
        <xsl:attribute name="xml:id">
          <xsl:value-of select="@xml:id"/>
        </xsl:attribute>
      </xsl:if>
      <xsl:choose>
        <xsl:when test="@cert and normalize-space(@cert) != ''">
          <alix:field name="cert" type="category" value="{normalize-space(@cert)}"/>
        </xsl:when>
        <xsl:when test="/*/@cert and normalize-space(/*/@cert) != ''">
          <alix:field name="cert" type="category" value="{normalize-space(/*/@cert)}"/>
        </xsl:when>
      </xsl:choose>
      <xsl:choose>
        <xsl:when test="@type and normalize-space(@type) != ''">
          <alix:field name="type" type="category" value="{normalize-space(@type)}"/>
        </xsl:when>
        <xsl:when test="/*/@type and normalize-space(/*/@type) != ''">
          <alix:field name="type" type="category" value="{normalize-space(/*/@type)}"/>
        </xsl:when>
      </xsl:choose>
      <xsl:variable name="local-byline">
        <xsl:apply-templates select="$bibl" mode="byline"/>
      </xsl:variable>
      <xsl:variable name="byline">
        <xsl:choose>
          <xsl:when test="normalize-space($local-byline) != ''">
            <xsl:copy-of select="$local-byline"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:copy-of select="$byline"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <xsl:if test="normalize-space($byline) != ''">
        <alix:field name="byline" type="store">
          <xsl:value-of select="normalize-space($byline)"/>
        </alix:field>
      </xsl:if>
      <!-- TODO, handle better local authors -->
      <xsl:copy-of select="$author-fields"/>
      <!-- local date or replicate book date ? -->
      <xsl:variable name="chapyear" select="substring(@when, 1, 4)"/>
      <xsl:variable name="bookyear" select="substring($docdate, 1, 4)"/>
      <xsl:variable name="year">
        <xsl:choose>
          <xsl:when test="string-length($chapyear) = 4 and translate($chapyear, '0123456789', '') = ''">
            <xsl:value-of select="$chapyear"/>
          </xsl:when>
          <xsl:when test="string-length($bookyear) = 4 and translate($bookyear, '0123456789', '') = ''">
            <xsl:value-of select="$bookyear"/>
          </xsl:when>
        </xsl:choose>
      </xsl:variable>
      <xsl:if test="$year != ''">
        <alix:field name="year" type="int" value="{$year}"/>
      </xsl:if>
      <xsl:if test="/*/@type and normalize-space(/*/@xml:id) != ''">
        <alix:field name="bookid" type="category" value="{normalize-space(/*/@xml:id)}"/>
      </xsl:if>
      <xsl:variable name="booktitle">
        <xsl:choose>
          <xsl:when test="$bibl/tei:monogr/tei:title[normalize-space(.) != '']">
            <xsl:apply-templates select="$bibl/tei:monogr/tei:title[normalize-space(.) != ''][1]/node()"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:copy-of select="$doctitle"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <alix:field name="booktitle" type="store">
        <xsl:copy-of select="$booktitle"/>
      </alix:field>
      <xsl:variable name="chapter-title">
        <xsl:choose>
          <xsl:when test="$bibl/tei:analytic/tei:title[normalize-space(.) != '']">
            <xsl:apply-templates select="$bibl/tei:analytic/tei:title[normalize-space(.) != ''][1]/node()"/>
          </xsl:when>
          <xsl:otherwise>
            <xsl:apply-templates select="tei:head[1]" mode="title"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:variable>
      <alix:field name="title" type="store">
        <xsl:copy-of select="$chapter-title"/>
      </alix:field>
      <xsl:call-template name="alix:docline">
        <xsl:with-param name="hit" select="tei:note[@type = 'bibl']/tei:bibl[@type = 'hit']"/>
        <xsl:with-param name="byline" select="$byline"/>
        <xsl:with-param name="year" select="$year"/>
        <xsl:with-param name="title" select="$booktitle"/>
        <xsl:with-param name="subtitle" select="$chapter-title"/>
      </xsl:call-template>
      <!-- If source -->
      <xsl:for-each select="(tei:head/tei:note/tei:bibl[@type = 'source'])[1]">
        <alix:field name="source" type="store">
          <xsl:apply-templates/>
        </alix:field>
      </xsl:for-each>

      <xsl:call-template name="note-bibl"/>
      <!-- replication of tags from parent -->
      <xsl:copy-of select="$tags"/>
      <xsl:copy-of select="$info"/>
      <!-- by chapter metadata -->

      <alix:field name="toclocal" type="store">
        <xsl:call-template name="toclocal"/>
      </alix:field>
      <xsl:variable name="first-div" select="(
        tei:back | tei:body | tei:front | tei:group
        | tei:div | tei:div0 | tei:div1 | tei:div2 | tei:div3 | tei:div4 | tei:div5 | tei:div6
        )[1][../descendant::*[key('split', generate-id())]]"/>
      <xsl:call-template name="alix:content">
        <xsl:with-param name="doctype" select="'chapter'"/>
        <xsl:with-param name="byline" select="$byline"/>
        <xsl:with-param name="year" select="$year"/>
        <xsl:with-param name="stop" select="$first-div"/>
      </xsl:call-template>
      <!-- get the internal links -->
      <xsl:call-template name="links"/>
    </alix:chapter>
  </xsl:template>
  <!-- Shared text layout. A split parent contributes only its leading content. -->
  <xsl:template name="alix:content">
    <xsl:param name="container" select="."/>
    <xsl:param name="doctype"/>
    <xsl:param name="byline"/>
    <xsl:param name="year"/>
    <xsl:param name="stop" select="/.."/>
    <xsl:param name="footnote-scope" select="."/>
    <xsl:variable name="first" select="($container/tei:*[
      not(self::tei:argument or self::tei:byline or self::tei:cb or self::tei:dateline
        or self::tei:docAuthor or self::tei:docDate or self::tei:epigraph or self::tei:head
        or self::tei:index or self::tei:opener or self::tei:pb or self::tei:salute
        or self::tei:signed or self::tei:note[@type = 'bibl'])
      ][not($stop) or following-sibling::*[generate-id() = generate-id($stop)]])[1]"/>
    <alix:field name="content" type="text">
      <div class="{$doctype}-flow{$hourglass}" data-slug="{@xml:id}">
        <xsl:if test="normalize-space($byline) != ''">
          <xsl:attribute name="data-byline"><xsl:value-of select="normalize-space($byline)"/></xsl:attribute>
        </xsl:if>
        <xsl:if test="normalize-space($year) != ''">
          <xsl:attribute name="data-year"><xsl:value-of select="normalize-space($year)"/></xsl:attribute>
        </xsl:if>
        <header class="{$doctype}-header">
          <xsl:apply-templates select="$first/preceding-sibling::node()">
            <xsl:with-param name="level" select="1"/>
          </xsl:apply-templates>
        </header>
        <div>
          <xsl:attribute name="class">
            <xsl:text>col2</xsl:text>
            <xsl:if test="$rights != ''"> rights</xsl:if>
          </xsl:attribute>
          <div class="body">
            <xsl:if test="$doctype = 'chapter'"><xsl:value-of select="$lf"/></xsl:if>
            <xsl:apply-templates select="$first | $first/following-sibling::node()[not($stop) or following-sibling::*[generate-id() = generate-id($stop)]]">
              <xsl:with-param name="level" select="1"/>
            </xsl:apply-templates>
          </div>
          <xsl:choose>
            <xsl:when test="$stop">
              <xsl:call-template name="footnotes">
                <xsl:with-param name="tei" select="$stop/preceding-sibling::node()"/>
              </xsl:call-template>
            </xsl:when>
            <xsl:when test="$doctype = 'chapter'">
              <xsl:call-template name="footnotes"/>
            </xsl:when>
            <xsl:otherwise>
              <xsl:call-template name="footnotes">
                <xsl:with-param name="tei" select="$footnote-scope"/>
              </xsl:call-template>
            </xsl:otherwise>
          </xsl:choose>
        </div>
      </div>
    </alix:field>
  </xsl:template>

  <!-- links supposed internal -->
  <xsl:template name="links">
    <xsl:variable name="links">
      <xsl:for-each select=".//tei:ref">
        <xsl:sort select="@target"/>
        <xsl:variable name="target" select="normalize-space(@target)"/>
        <xsl:choose>
          <xsl:when test="$target = ''"/>
          <xsl:when test="starts-with($target, 'http')"/>
          <xsl:otherwise>
            <alix:field name="link" type="facet" value="{$target}"/>
          </xsl:otherwise>
        </xsl:choose>
      </xsl:for-each>
    </xsl:variable>
    <xsl:for-each select="exslt:node-set($links)/*">
      <xsl:variable name="value" select="@value"/>
      <xsl:choose>
        <xsl:when test="preceding-sibling::*[@value = $value]"/>
        <xsl:otherwise>
          <xsl:copy-of select="."/>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>
  <!-- Terms in subtitle could be boosted ? -->
  <xsl:template name="children">
    <xsl:for-each select=".//tei:div">
      <alix:field name="child" type="text">
        <xsl:apply-templates select="." mode="title"/>
      </alix:field>
    </xsl:for-each>
  </xsl:template>
  <xsl:template name="parents">
    <xsl:for-each select="ancestor-or-self::*">
      <!-- <xsl:sort order="descending" select="position()"/> -->
      <xsl:choose>
        <xsl:when test="self::tei:TEI"/>
        <xsl:when test="self::tei:text"/>
        <xsl:when test="self::tei:body"/>
        <xsl:otherwise>
          <alix:field name="parent" type="text">
            <xsl:apply-templates select="." mode="title"/>
          </alix:field>
        </xsl:otherwise>
      </xsl:choose>
    </xsl:for-each>
  </xsl:template>

  <xsl:template name="note-bibl">
    <xsl:for-each select="tei:note[@type = 'bibl'][1]">
      <xsl:for-each select="processing-instruction('title')">
        <alix:field name="html:title" type="store">
          <xsl:value-of select="."/>
        </alix:field>
      </xsl:for-each>
      <xsl:for-each select="processing-instruction('JSON-LD')">
        <alix:field name="json-ld" type="store">
          <xsl:value-of select="."/>
        </alix:field>
      </xsl:for-each>
    </xsl:for-each>
  </xsl:template>

  <xsl:template match="tei:note[@type = 'bibl']" priority="2">
    <!-- metadata, no output -->
  </xsl:template>
</xsl:transform>
